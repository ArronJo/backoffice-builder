package backoffice.server.audit

import backoffice.audit.AuditChainHasher
import backoffice.server.db.DbTime
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.util.UUID
import javax.sql.DataSource

/**
 * 체인 작업기 — 대기 표의 줄을 번호 순으로 모두 읽어 `prevHash` · `hash` 를 계산하고 체인 표에 넣는다
 * (docs/09. 감사 로그/01. 요구사항.md §4-9 · §4-18). 체인 표 INSERT 와 같은 트랜잭션에서 대기 줄을 지운다.
 * 한 번에 하나만 일한다 — 임대 잠금 30초, 일하는 동안 연장 (docs/13. 기술 스택.md §2-6).
 * `rowMac` 이 맞지 않는 줄을 만나면 넣지 않고 멈추고 경보를 낸다 — 업무는 계속된다 (§4-14 · §4-10). 다시 돌리려면 서버를 다시 띄운다.
 * 지금 kid 가 아닌 대기 줄도 같이 멈춘다 — 그래서 끌 때 대기 표를 비워 두어, 키를 바꾼 뒤 옛 kid 줄이 남지 않게 한다 (docs/10. 암호화/03. 해시.md §3-5-1).
 */
@Component
class ChainWorker(
    private val jdbc: JdbcClient,
    private val hasher: AuditChainHasher,
    private val alerts: Alerts,
    dataSource: DataSource,
) {
    private val log = LoggerFactory.getLogger(ChainWorker::class.java)

    // 작업기는 JDBC 만 쓴다 — 세이브포인트(§4-5)를 쓰려고 JDBC 트랜잭션 관리자를 따로 둔다
    private val tx = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val owner = "worker-" + UUID.randomUUID()
    private val json = JsonMapper.builder().build()

    @Volatile
    private var stopped: Long? = null

    /** 변조된 대기 줄을 만나 멈췄으면 그 대기 번호 */
    fun stoppedAt(): Long? = stopped

    @Scheduled(fixedDelay = 2000, initialDelay = 2000)
    fun scheduled() {
        runCatching { tick() }.onFailure { log.warn("체인 작업기 실행 실패 — 다음 차례에 다시 한다: {}", it.javaClass.simpleName) }
    }

    /** 끌 때 대기 표를 비운다 — [Aggregates] 가 끌 때 쓴 묶음 기록까지 (Aggregates 가 이 빈에 기대어 먼저 정리된다) */
    @PreDestroy
    fun drain() {
        runCatching { tick() }.onFailure { log.warn("끌 때 대기 표 비우기 실패 — 남은 줄은 다음 기동 때 넣는다: {}", it.javaClass.simpleName) }
    }

    /** 대기 줄을 모두 체인에 넣는다. @return 넣은 줄 수 */
    @Synchronized
    fun tick(): Int {
        if (stopped != null) return 0
        if (!lease()) return 0
        val pending =
            jdbc
                .sql("SELECT seq, record, row_mac, kid FROM bo_audit_outbox ORDER BY seq")
                .query { rs, _ -> Pending(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getObject(4)?.let { (it as Number).toInt() }) }
                .list()
        var n = 0
        for (p in pending) {
            val seq = p.seq
            val record = p.record
            val ok =
                tx.execute { status ->
                    if (!lease()) return@execute false
                    if (!hasher.rowMatches(record, p.rowMac, p.kid)) {
                        stopped = seq
                        return@execute false
                    }
                    val node = json.readTree(record)
                    var attempt = 0
                    while (true) {
                        val prev =
                            jdbc
                                .sql("SELECT hash FROM bo_audit_chain ORDER BY seq DESC LIMIT 1")
                                .query(String::class.java)
                                .optional()
                                .orElse(AuditChainHasher.GENESIS)
                        val sp = status.createSavepoint()
                        try {
                            jdbc
                                .sql(
                                    "INSERT INTO bo_audit_chain (record, prev_hash, hash, kid, occurred_at, actor, action, result, chained_at) " +
                                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ${DbTime.NOW})",
                                ).params(
                                    record,
                                    prev,
                                    hasher.hash(prev, record),
                                    hasher.activeKid,
                                    node.path("occurredAt").asString(),
                                    node.path("actor").asString(),
                                    node.path("action").asString(),
                                    node.path("result").asString(),
                                ).update()
                            status.releaseSavepoint(sp)
                            break
                        } catch (e: DataIntegrityViolationException) {
                            // 같은 prevHash 를 다른 작업기가 먼저 썼다 — 세이브포인트까지 되돌리고 마지막 줄을 다시 읽는다 (§1-5 · §4-5)
                            status.rollbackToSavepoint(sp)
                            if (++attempt >= MAX_RETRY) throw e
                        }
                    }
                    jdbc.sql("DELETE FROM bo_audit_outbox WHERE seq = ?").param(seq).update()
                    true
                }
            if (stopped != null) {
                alerts.raise(Alerts.Code.AUDIT_CHAIN_STOPPED, "변조된 대기 줄을 발견해 체인 작업기가 멈췄다 — 대기 번호=$seq")
                break
            }
            if (!ok) break
            n++
        }
        return n
    }

    /** 임대 잠금 — 1행을 바꾸면 잠금을 가진 것이다 (처음 잡기 · 연장 모두 같은 SQL, docs/13. 기술 스택.md §2-6) */
    private fun lease(): Boolean {
        jdbc.sql("INSERT OR IGNORE INTO bo_chain_lock (id, owner, expires_at) VALUES (1, '', '1970-01-01T00:00:00.000Z')").update()
        return jdbc
            .sql("UPDATE bo_chain_lock SET owner = ?, expires_at = ${DbTime.plusSeconds(LEASE_SECONDS)} WHERE id = 1 AND (owner = ? OR expires_at < ${DbTime.NOW})")
            .params(owner, owner)
            .update() == 1
    }

    private data class Pending(
        val seq: Long,
        val record: String,
        val rowMac: String,
        val kid: Int?,
    )

    companion object {
        private const val LEASE_SECONDS = 30L
        private const val MAX_RETRY = 5
    }
}
