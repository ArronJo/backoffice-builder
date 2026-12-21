package backoffice.server.audit

import backoffice.server.db.DbTime
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.DependsOn
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * 한 건씩 남기지 않고 묶어 남기는 기록 — 쏟아지는 요청이 대기 표 · 체인을 채우지 않게.
 * - IP 허용 목록 밖 거절: 접속 IP 마다 1분 (docs/09. 감사 로그/01. 요구사항.md §4-12)
 * - 차단 IP 거절: 접속 IP 마다 1분 (docs/01. 접근 통제.md §2-6)
 * - 요청 횟수 제한: actor 마다 1분 (§4-8)
 * - 세션 상태 확인: 세션마다 1시간 (§4-19)
 * 묶음의 `request` 에는 건수 · 기간을 문자열로 넣는다.
 */
@Component
// 끌 때 이 빈의 묶음 기록(flushAll)이 먼저 대기 표에 들어간 뒤 ChainWorker.drain 이 비운다 — 기대는 쪽이 먼저 정리된다
@DependsOn("chainWorker")
class Aggregates(
    private val writer: AuditWriter,
    txm: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(Aggregates::class.java)
    private val tx = TransactionTemplate(txm)

    private data class Key(
        val action: String,
        val actor: String,
        val group: String,
    )

    private class Window(
        val from: Instant,
        val length: Duration,
        val method: String,
    ) {
        @Volatile var to: Instant = from
        val count =
            java.util.concurrent.atomic
                .AtomicLong()
    }

    private val windows = ConcurrentHashMap<Key, Window>()
    private val perAction = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()

    // 주소는 대역(IPv4 /24 · IPv6 /64)으로 묶는다 — 주소를 바꿔 가며 보내도 줄이 늘지 않게 (보안 스캔, 2026-12-11)
    fun ipDenied(
        ip: String,
        method: String,
    ) = backoffice.server.access.IpPrefix
        .group(ip)
        .let { add(Key("IP_DENIED", it, it), Duration.ofMinutes(1), method) }

    fun ipBlocked(
        ip: String,
        method: String,
    ) = backoffice.server.access.IpPrefix
        .group(ip)
        .let { add(Key("IP_BLOCKED", it, it), Duration.ofMinutes(1), method) }

    fun rateLimited(
        actor: String,
        method: String,
    ) = add(Key("RATE_LIMITED", actor, actor), Duration.ofMinutes(1), method)

    fun sessionStatus(
        sessionKey: String,
        actor: String,
    ) = add(Key("SESSION_STATUS", actor, sessionKey), Duration.ofHours(1), "POST")

    private fun add(
        key: Key,
        length: Duration,
        method: String,
    ) {
        val now = Instant.now()
        // 키 수에 상한을 둔다 — 동작마다 따로 센다. 한 동작(IP_DENIED 등)이 넘쳐도 다른 동작(RATE_LIMITED · SESSION_STATUS)의 자리를 빼앗지 않는다.
        // 넘치면 그 동작의 한 묶음에 모은다 (보안 스캔, 2026-12-11)
        val used =
            perAction.computeIfAbsent(key.action) {
                java.util.concurrent.atomic
                    .AtomicInteger()
            }
        val k = if (used.get() >= capFor(key.action) && !windows.containsKey(key)) Key(key.action, OVERFLOW_ACTOR, OVERFLOW_ACTOR) else key
        val w = windows.computeIfAbsent(k) { used.incrementAndGet().let { Window(now, length, method) } }
        w.count.incrementAndGet()
        w.to = now
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 15_000)
    fun flushExpired() = flush(force = false)

    @PreDestroy
    fun flushAll() = flush(force = true)

    private fun flush(force: Boolean) {
        val now = Instant.now()
        for ((key, w) in windows.entries.toList()) {
            if (!force && w.from.plus(w.length).isAfter(now)) continue
            if (!windows.remove(key, w)) continue
            perAction[key.action]?.decrementAndGet()
            val request = mapOf("count" to w.count.get().toString(), "from" to DbTime.format(w.from), "to" to DbTime.format(w.to))
            val result = if (key.action == "SESSION_STATUS") "SUCCESS" else key.action
            runCatching { tx.executeWithoutResult { writer.write(writer.record(key.action, key.actor, w.method, request, result, occurredAt = w.from)) } }
                .onFailure { log.error("묶음 감사 기록 실패 — {} 건수={}", key.action, w.count.get()) }
        }
    }

    private companion object {
        const val MAX_KEYS_PER_ACTION = 2_500

        /**
         * 접속 주소로 묶는 동작(허용 목록 밖 · 차단 IP 거절)의 1분 키 상한 — 로그인 없이 대역을 바꿔 가며 보내면 지울 수 없는 체인에
         * 1분마다 상한만큼 줄이 쌓인다. 정상 운영에서 1분에 거절되는 대역이 이만큼 많을 일은 없다 (보안 스캔 확인, 2026-12-11)
         */
        const val MAX_IP_KEYS_PER_ACTION = 100

        fun capFor(action: String) = if (action == "IP_DENIED" || action == "IP_BLOCKED") MAX_IP_KEYS_PER_ACTION else MAX_KEYS_PER_ACTION

        /** 상한을 넘긴 묶음의 actor — 실제 주소 · 계정이 아니다 */
        const val OVERFLOW_ACTOR = "<상한 초과>"
    }
}
