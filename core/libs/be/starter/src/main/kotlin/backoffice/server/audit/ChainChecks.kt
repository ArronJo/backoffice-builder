package backoffice.server.audit

import backoffice.audit.AuditChainHasher
import backoffice.server.db.DbTime
import backoffice.server.db.args
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 감사 로그 배치 — 대기 표 밀림 감시 (docs/09. 감사 로그/01. 요구사항.md §4-16) · 날마다 체인 검증 (§5-9) · 5년 지난 줄 정리 (§5-4 ~ §5-6).
 */
@Component
class ChainChecks(
    private val jdbc: JdbcClient,
    private val hasher: AuditChainHasher,
    private val alerts: Alerts,
    private val writer: AuditWriter,
    private val worker: ChainWorker,
    private val props: backoffice.server.config.BackofficeProperties,
    txm: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(ChainChecks::class.java)
    private val tx = TransactionTemplate(txm)
    private val json = JsonMapper.builder().build()

    /** 검증 · 정리는 동시에 하나만 */
    private val verifying = AtomicBoolean(false)

    data class VerifyResult(
        val verifiedAt: String,
        val ok: Boolean,
        val firstBad: Long?,
    )

    /** 가장 오래된 대기 줄이 기준(기본 5분)을 넘으면 경보 (§4-16 · §4-22) */
    @Scheduled(fixedDelay = 60_000, initialDelay = 10_000)
    fun watchDelay() {
        val minutes = props.audit.delayAlertMinutes.toLong()
        val late =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_audit_outbox WHERE created_at < ${DbTime.plusSeconds(-minutes * 60)}")
                .query(Long::class.java)
                .single()
        if (late > 0) {
            val total = jdbc.sql("SELECT COUNT(*) FROM bo_audit_outbox").query(Long::class.java).single()
            alerts.raise(Alerts.Code.AUDIT_CHAIN_DELAYED, "대기 표의 가장 오래된 줄이 ${minutes}분 넘게 남아 있다 — 건수=$total")
        } else {
            alerts.clear(Alerts.Code.AUDIT_CHAIN_DELAYED)
        }
    }

    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    fun dailyVerify() {
        runCatching { verifyIfIdle() }.onFailure { log.error("체인 검증 배치 실행 실패: {}", it.javaClass.simpleName) }
    }

    /** 전체 체인을 읽는 무거운 작업이라 동시에 하나만 돈다 — 이미 도는 중이면 null (§5-9) */
    fun verifyIfIdle(): VerifyResult? {
        if (!verifying.compareAndSet(false, true)) return null
        try {
            return verify()
        } finally {
            verifying.set(false)
        }
    }

    /**
     * 남은 첫 줄부터 검증한다. 첫 줄의 prevHash 는 `0×64` 이거나 정리 기록의 "지운 마지막 줄의 hash" 여야 하고, 번호는 1 또는 그 줄 번호 + 1 부터 1씩 커져야 한다 (§5-6).
     * 조회용 사본 칸(occurred_at · actor · action · result)이 레코드와 같은지도 본다 (§5-8).
     * 한 줄씩 읽으며 본다 — 5년치를 한꺼번에 올리면 메모리가 모자라 검증이 조용히 멈춘다 (소스 검수, 2026-12-27).
     */
    fun verify(): VerifyResult {
        val firstPrev = mapOf(AuditChainHasher.GENESIS to 1L) + purges()
        var firstBad: Long? = null
        var last: AuditChainHasher.Row? = null
        var firstActive: AuditChainHasher.Row? = null
        var count = 0L
        val broken =
            jdbc
                .sql("SELECT seq, record, prev_hash, hash, occurred_at, actor, action, result, kid FROM bo_audit_chain ORDER BY seq")
                .query { rs, _ ->
                    val rawKid = rs.getObject(9)
                    val kid = (rawKid as? Number)?.toInt()
                    val row = AuditChainHasher.Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), kid)
                    // 읽을 수 없게 고친 줄도 어긋난 줄이다 — 예외로 끝나면 경보가 나가지 않는다
                    val copiesOk =
                        (rawKid == null || kid != null) &&
                            runCatching {
                                val n = json.readTree(row.record)
                                COPIES.withIndex().all { (i, name) -> n.path(name).asString() == rs.getString(COPIES_AT + i) }
                            }.getOrDefault(false)
                    if (!copiesOk && firstBad == null) firstBad = row.seq
                    if (firstActive == null && row.kid == hasher.activeKid) firstActive = row
                    last = row
                    count++
                    row
                }.stream()
                .use { rows ->
                    val each = rows.iterator()
                    // 어긋난 줄을 찾은 뒤에도 끝까지 읽는다 — 아래에서 체인의 끝을 남긴다
                    hasher.firstBroken(each.asSequence(), firstPrev).also { while (each.hasNext()) each.next() }
                }
        val bad = listOfNotNull(broken, firstBad).minOrNull()
        jdbc
            .sql(
                "INSERT INTO bo_chain_verify (id, verified_at, ok, first_bad) VALUES (1, ${DbTime.NOW}, ?, ?) " +
                    "ON CONFLICT(id) DO UPDATE SET verified_at = excluded.verified_at, ok = excluded.ok, first_bad = excluded.first_bad",
            ).args(if (bad == null) 1 else 0, bad)
            .update()
        // 체인의 끝 — 끝쪽 줄을 지우면 남은 줄끼리는 이어져 있어 검증을 통과한다. 끝 번호와 해시를 DB 밖(서버 로그)에 남겨,
        // 다음 검증 때 번호가 줄었거나 같은 번호의 해시가 달라졌는지 로그와 견줄 수 있게 한다
        last?.let { log.info("감사 체인 끝 — 줄 번호={} hash={} 줄 수={}", it.seq, AuditChainHasher.forLog(it.hash), count) }
        if (hasher.activeKidUnpinned()) {
            // 참고값일 뿐 — 이 값을 설정에 옮기기 전에 교체 직후의 기동 로그와 맞는지 본다 (docs/10. 암호화/03. 해시.md §3-5-1)
            log.warn(
                "!!! 감사 로그 키 교체 시점 미설정 — kid {} 의 첫 줄 hash={}. backoffice.keys.hmac-kid-from 에 {}:<hash> 로 적기 전에는 옛 키로 끝쪽을 다시 쓴 것을 잡지 못한다",
                hasher.activeKid,
                firstActive?.let { AuditChainHasher.forLog(it.hash) },
                hasher.activeKid,
            )
        }
        if (bad != null) {
            alerts.raise(Alerts.Code.AUDIT_CHAIN_BROKEN, "체인 검증에 실패했다 — 처음 어긋난 줄 번호=$bad")
        } else {
            alerts.clear(Alerts.Code.AUDIT_CHAIN_BROKEN)
        }
        return lastVerify()!!
    }

    fun lastVerify(): VerifyResult? =
        jdbc
            .sql("SELECT verified_at, ok, first_bad FROM bo_chain_verify WHERE id = 1")
            .query { rs, _ -> VerifyResult(rs.getString(1), rs.getInt(2) == 1, rs.getObject(3)?.let { (it as Number).toLong() }) }
            .optional()
            .orElse(null)

    /**
     * 정리 기록마다 — 지운 마지막 줄의 hash → 남은 첫 줄의 번호. 가장 최근 것만 보면, 정리 기록이 체인에 들어가고 아직 지우지 않은 동안 거짓 경보가 난다.
     * 앞선 정리에서 이어지는 것은 줄이 더 남아 있는 것이라 몰래 지운 것이 아니다. 읽을 수 없는 기록은 건너뛴다 — 그 줄은 [verify] 가 어긋난 줄로 잡는다
     */
    private fun purges(): List<Pair<String, Long>> =
        jdbc
            .sql("SELECT record FROM bo_audit_chain WHERE action = 'AUDIT_PURGE'")
            .query(String::class.java)
            .list()
            .mapNotNull {
                runCatching {
                    val request = json.readTree(it).path("request")
                    request.path("lastHash").asString() to request.path("toSeq").asString().toLong() + 1
                }.getOrNull()
            }

    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    fun dailyPurge() {
        // 검증이 읽는 중이면 지우지 않는다 — 다음 날 다시 한다
        if (!verifying.compareAndSet(false, true)) {
            log.warn("체인 검증이 도는 중이라 감사 로그 정리를 다음 차례로 미룬다")
            return
        }
        try {
            runCatching { purge(RETENTION_YEARS) }.onFailure { log.error("감사 로그 정리 배치 실행 실패: {}", it.javaClass.simpleName) }
        } finally {
            verifying.set(false)
        }
    }

    /**
     * [years] 년 지난 줄을 지운다 — 체인 앞에서부터 이어진 묶음만. 남은 줄은 한 바이트도 바꾸지 않는다 (§5-4).
     * 지우기 전에 정리 기록(AUDIT_PURGE)을 붙이고, 그것이 체인에 들어간 것을 확인한 뒤에 지운다 (§5-5).
     * @return 지운 줄 수
     */
    fun purge(years: Long): Int {
        val cutoff = DbTime.minusYears(years)
        val firstNew =
            jdbc
                .sql("SELECT MIN(seq) FROM bo_audit_chain WHERE occurred_at >= $cutoff")
                .query(Long::class.java)
                .optional()
                .orElse(null)
        val range =
            jdbc
                .sql(
                    "SELECT MIN(seq), MAX(seq), COUNT(*) FROM bo_audit_chain WHERE occurred_at < $cutoff" +
                        (if (firstNew != null) " AND seq < $firstNew" else ""),
                ).query { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.getLong(3)) }
                .single()
        if (range.third == 0L) return 0
        val (from, to, count) = range
        val edge =
            jdbc
                .sql("SELECT seq, occurred_at, hash FROM bo_audit_chain WHERE seq IN (?, ?) ORDER BY seq")
                .params(from, to)
                .query { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getString(3)) }
                .list()
        val request =
            mapOf(
                "fromSeq" to from.toString(),
                "toSeq" to to.toString(),
                "fromAt" to edge.first().second,
                "toAt" to edge.last().second,
                "count" to count.toString(),
                // 해시는 개인정보 패턴 검사를 거치지 않게 — 가려지면 정리 뒤 체인을 이을 수 없다 (docs/09. 감사 로그/01. 요구사항.md §5-6)
                "lastHash" to AuditWriter.Verbatim(edge.last().third),
            )
        tx.executeWithoutResult { writer.batch("audit-purge", "AUDIT_PURGE", request) }
        worker.tick()
        val chained =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_audit_chain WHERE action = 'AUDIT_PURGE' AND record LIKE ?")
                .param("%\"lastHash\":\"${edge.last().third}\"%")
                .query(Long::class.java)
                .single()
        check(chained > 0) { "정리 기록이 아직 체인에 들어가지 않았다 — 지우지 않는다" }
        return tx.execute { jdbc.sql("DELETE FROM bo_audit_chain WHERE seq BETWEEN ? AND ?").params(from, to).update() }
    }

    companion object {
        /** 감사 로그 보관 5년 (docs/09. 감사 로그/01. 요구사항.md §5-3) */
        const val RETENTION_YEARS = 5L

        /** 레코드에서 옮겨 적은 조회용 칸 — [verify] 의 SELECT 다섯째 칸부터 이 순서 */
        private val COPIES = listOf("occurredAt", "actor", "action", "result")
        private const val COPIES_AT = 5
    }
}
