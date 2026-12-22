package backoffice.server.access

import backoffice.server.audit.AuditWriter
import backoffice.server.config.BackofficeProperties
import backoffice.server.db.DbTime
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.web.util.matcher.IpAddressMatcher
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.ConcurrentHashMap

/**
 * IP 자동 차단 판정 (docs/01. 접근 통제.md §2-3). 기준을 넘으면 `bo_ip_block` 에 넣고 감사 로그 `IP_BLOCK` 을 남긴다.
 * 1. 같은 API 연타 — 같은 사람(로그인 전은 IP)이 같은 API 를 짧은 시간에 여러 번
 * 2. 로그인 대입 — 같은 IP 의 로그인 실패 (ID 합산)
 * 3. 화면이 만들지 않는 요청 — 없는 API · POST 아님 · 따옴표 없는 숫자 · 봉투 위변조 · 1회용 번호 재사용 · 등급 밖 API
 * 4. 요청 횟수 제한 반복 — 서로 다른 1분 구간에서 429
 * 개수는 이 서버 메모리에서 센다 (서버가 여럿이면 서버마다 따로). 차단은 관리자가 풀 때까지 간다.
 */
@Component
class IpBlockGuard(
    props: BackofficeProperties,
    private val list: IpBlockList,
    private val jdbc: JdbcClient,
    private val writer: AuditWriter,
    txm: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(IpBlockGuard::class.java)
    private val cfg = props.access.block
    private val noProxy = props.access.trustedProxies.none { it.isNotBlank() }
    private val proxies =
        props.access.trustedProxies
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map(::IpAddressMatcher)
    private val tx = TransactionTemplate(txm).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /** 자동 차단 사유 — `bo_ip_block.reason` 값. 수동 차단은 [ADMIN] */
    enum class Reason { BURST, LOGIN_FAILURES, ABNORMAL, RATE_LIMITED }

    /** 같은 API 연타 — 키는 사람 + API 이름. 로그인 실패 · 비정상 요청과 표를 나눈다: 연타 키를 채워 비워도 그 집계는 지워지지 않게 */
    private val bursts = ConcurrentHashMap<String, ArrayDeque<Long>>()

    /** 로그인 실패 · 비정상 요청 — 키는 IP 뿐이다 */
    private val counters = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val rateMinutes = ConcurrentHashMap<String, ArrayDeque<Long>>()

    @PostConstruct
    fun announce() {
        if (cfg.auto) {
            log.info(
                "IP 자동 차단: 켜짐 — 같은 API {}ms 안 {}회 · 로그인 실패 {}분 안 {}회 · 비정상 요청 {}분 안 {}회 · 429 {}분 안 {}개 구간",
                cfg.burstMillis,
                cfg.burstCount,
                cfg.loginMinutes,
                cfg.loginFailures,
                cfg.abnormalMinutes,
                cfg.abnormal,
                cfg.rateLimitedWindowMinutes,
                cfg.rateLimitedMinutes,
            )
            // 신뢰 프록시가 없으면 화면 서버를 거친 모든 사용자가 화면 서버 주소(보통 127.0.0.1)로 보인다.
            // 그 주소는 자동 차단하지 않으므로 화면을 거친 요청에는 자동 차단이 듣지 않는다 (docs/01. 접근 통제.md §2-8)
            if (noProxy) {
                log.warn(
                    "!!! IP 자동 차단 경고 — 신뢰 프록시(backoffice.access.trusted-proxies)가 비어 있다. 화면 서버를 거친 모든 사용자가 화면 서버 주소로 보이고, " +
                        "그 주소는 자동 차단하지 않는다 — 화면을 거친 요청에는 IP 자동 차단이 듣지 않는다 (docs/01. 접근 통제.md §1-6-1 · §2-8)",
                )
            }
        } else {
            log.warn("!!! IP 자동 차단: 꺼짐 (backoffice.access.block.auto=false) — 수동 차단만 동작한다")
        }
    }

    /** 이미 막힌 IP 인가 */
    fun isBlocked(ip: String): Boolean = list.isBlocked(ip)

    /**
     * 1. 같은 API 연타 — 이번 요청으로 막았으면 true.
     * [api] 는 카탈로그의 API 이름이다. 모르는 주소는 모두 한 키로 센다 — 요청 주소를 그대로 키로 쓰면 주소를 바꿔 가며 키를 무한히 만들 수 있다
     */
    fun request(
        ip: String,
        who: String,
        api: String?,
        path: String,
    ): Boolean {
        // 글 하나에 든 그림을 화면이 한꺼번에 불러온다 — 세면 그림 10장짜리 글을 연 사람이 막힌다. 요청 횟수 제한은 그대로 걸린다
        if (api != null && path.endsWith(IMAGE_API)) return false
        if (!cfg.auto || !hit(bursts, "$who ${api ?: UNKNOWN_API}", cfg.burstMillis, cfg.burstCount, cfg.burstMillis)) return false
        return block(ip, Reason.BURST, "${path.take(MAX_PATH)} ${cfg.burstMillis}ms 안 ${cfg.burstCount}회")
    }

    /** 2. 로그인 대입 */
    fun loginFailed(ip: String) {
        if (!cfg.auto || !hit(counters, "login ${IpPrefix.key(ip)}", cfg.loginMinutes * MINUTE, cfg.loginFailures, counterWindow())) return
        block(ip, Reason.LOGIN_FAILURES, "로그인 실패 ${cfg.loginMinutes}분 안 ${cfg.loginFailures}회")
    }

    /** 3. 화면이 만들지 않는 요청 — [kind] 는 마지막 요청의 종류 */
    fun abnormal(
        ip: String,
        kind: String,
    ) {
        if (!cfg.auto || !hit(counters, "abnormal ${IpPrefix.key(ip)}", cfg.abnormalMinutes * MINUTE, cfg.abnormal, counterWindow())) return
        block(ip, Reason.ABNORMAL, "화면이 만들지 않는 요청 ${cfg.abnormalMinutes}분 안 ${cfg.abnormal}회 (마지막: $kind)")
    }

    /** 4. 요청 횟수 제한 반복 — 1분 구간마다 한 번만 센다 */
    fun rateLimited(ip: String) {
        if (!cfg.auto) return
        val minute = now() / MINUTE
        val window = cfg.rateLimitedWindowMinutes
        var reached = false
        if (rateMinutes.size > MAX_KEYS) sweep(rateMinutes) { minute - (it.lastOrNull() ?: 0L) >= window }
        if (rateMinutes.size > MAX_KEYS) rateMinutes.keys.firstOrNull()?.let(rateMinutes::remove)
        rateMinutes.compute(IpPrefix.key(ip)) { _, q ->
            val d = q ?: ArrayDeque()
            while (d.isNotEmpty() && minute - d.first() >= window) d.removeFirst()
            if (d.lastOrNull() != minute) d.addLast(minute)
            if (d.size >= cfg.rateLimitedMinutes) {
                reached = true
                d.clear()
            }
            d
        }
        if (reached) block(ip, Reason.RATE_LIMITED, "요청 횟수 제한 ${window}분 안 ${cfg.rateLimitedMinutes}개 구간")
    }

    /** 오래된 키를 지운다 — 값(ArrayDeque)은 compute 안에서만 읽는다. 밖에서 읽으면 다른 요청이 고치는 중인 값을 본다 */
    private fun sweep(
        map: ConcurrentHashMap<String, ArrayDeque<Long>>,
        stale: (ArrayDeque<Long>) -> Boolean,
    ) {
        map.keys.forEach { k -> map.computeIfPresent(k) { _, d -> d.takeUnless(stale) } }
    }

    private fun counterWindow() = maxOf(cfg.loginMinutes, cfg.abnormalMinutes) * MINUTE

    /**
     * [windowMillis] 안의 건수가 [limit] 에 닿았는가 — 닿으면 그 키를 비운다.
     * 표가 [MAX_KEYS] 를 넘으면 [sweepMillis] 동안 쓰이지 않은 키만 지운다. 그래도 차 있으면 새 키를 넣지 않는다 —
     * 표 전체를 비우면 다른 IP 의 집계까지 지워진다
     */
    private fun hit(
        map: ConcurrentHashMap<String, ArrayDeque<Long>>,
        key: String,
        windowMillis: Long,
        limit: Int,
        sweepMillis: Long,
    ): Boolean {
        val now = now()
        var reached = false
        if (map.size > MAX_KEYS) sweep(map) { now - (it.lastOrNull() ?: 0L) >= sweepMillis }
        // 그래도 차 있으면 아무 키 하나를 내보낸다 — 새 키를 세지 않으면 표를 채우는 것만으로 다른 IP 의 집계가 꺼진다 (보안 스캔, 2026-12-11)
        if (map.size > MAX_KEYS && !map.containsKey(key)) map.keys.firstOrNull()?.let(map::remove)
        map.compute(key) { _, q ->
            val d = q ?: ArrayDeque()
            while (d.isNotEmpty() && now - d.first() >= windowMillis) d.removeFirst()
            d.addLast(now)
            if (d.size >= limit) {
                reached = true
                d.clear()
            }
            d
        }
        return reached
    }

    /** 차단을 넣고 기록한다. 이미 막힌 IP 면 새로 쓰지 않는다. 막혔으면 true */
    private fun block(
        ip: String,
        reason: Reason,
        detail: String,
    ): Boolean {
        if (list.isBlocked(ip)) return true
        // 화면 서버 · 신뢰 프록시 주소는 자동 차단하지 않는다 — 여러 사용자가 그 주소로 보여 한 사람 때문에 모두가 막힌다 (docs/01. 접근 통제.md §2-8)
        if (frontServer(ip)) {
            log.warn("IP 자동 차단 기준에 닿았지만 화면 서버 · 신뢰 프록시 주소라 막지 않았다 — {} 사유={} ({})", ip, reason, detail)
            return false
        }
        // IPv6 는 /64 대역을 막는다 — 주소 하나만 막으면 같은 대역의 다른 주소로 바꿔 계속 보낸다
        val entry = IpPrefix.key(ip)
        return try {
            tx.executeWithoutResult {
                val inserted =
                    jdbc
                        .sql("INSERT INTO bo_ip_block (entry, reason, detail, created_by, created_at) VALUES (?, ?, ?, ?, ${DbTime.NOW}) ON CONFLICT(entry) DO NOTHING")
                        .params(entry, reason.name, detail, ACTOR)
                        .update()
                if (inserted == 1) {
                    writer.write(writer.record(ACTION_BLOCK, ACTOR, "BATCH", linkedMapOf("entry" to entry, "reason" to reason.name, "detail" to detail), "SUCCESS"))
                }
            }
            list.refresh()
            log.warn("IP 자동 차단 — {} 사유={} ({})", entry, reason, detail)
            true
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log.error("IP 자동 차단을 기록하지 못해 막지 않았다 — {} 사유={}", ip, reason, e)
            false
        }
    }

    /** 화면 서버(루프백) · 신뢰 프록시 주소인가 — 여러 사용자가 이 주소로 보인다. 디바이스 관리의 차단 요청도 이 판정을 쓴다 (docs/01. 접근 통제.md §2-9) */
    fun frontServer(ip: String) = ip.startsWith("127.") || ip == "::1" || ip == "0:0:0:0:0:0:0:1" || proxies.any { runCatching { it.matches(ip) }.getOrDefault(false) }

    private fun now() = System.nanoTime() / NANOS_PER_MILLI

    companion object {
        const val IMAGE_API = "/image"
        const val ACTOR = "system:ip-block"
        const val ACTION_BLOCK = "IP_BLOCK"
        const val ACTION_UNBLOCK = "IP_UNBLOCK"
        const val ADMIN = "ADMIN"
        private const val MINUTE = 60_000L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val MAX_KEYS = 100_000
        private const val MAX_PATH = 100
        private const val UNKNOWN_API = "?"
    }
}
