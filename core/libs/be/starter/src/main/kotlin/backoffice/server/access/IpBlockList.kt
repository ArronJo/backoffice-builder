package backoffice.server.access

import backoffice.server.web.IpRules
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 차단 IP 목록(`bo_ip_block`) — 허용 목록 안이어도 여기 있으면 거절한다 (docs/01. 접근 통제.md §2).
 * 허용 목록(§1-5-2)과 같이 메모리에 사본을 두고, 이 서버에서 바꾼 직후와 10초마다 DB 에서 다시 읽는다.
 * DB 를 읽지 못하면 마지막으로 읽은 사본을 그대로 쓴다.
 */
@Component
class IpBlockList(
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(IpBlockList::class.java)

    /** 차단 항목 한 줄 */
    data class Blocked(
        val rule: IpRules.Rule,
        val reason: String,
        val detail: String,
        val createdBy: String,
        val createdAt: String,
    )

    @Volatile
    private var blocked: List<Blocked> = emptyList()

    init {
        refresh()
    }

    @Scheduled(fixedDelay = IpAllowList.REFRESH_MILLIS, initialDelay = IpAllowList.REFRESH_MILLIS)
    fun refresh() {
        try {
            blocked = load()
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log.warn("차단 IP 목록(bo_ip_block)을 읽지 못해 마지막으로 읽은 목록을 그대로 쓴다 — {}", e.toString())
        }
    }

    fun load(): List<Blocked> =
        jdbc
            .sql("SELECT entry, reason, detail, created_by, created_at FROM bo_ip_block ORDER BY created_at DESC, entry")
            .query { rs, _ ->
                val entry = rs.getString("entry")
                runCatching {
                    Blocked(IpRules.parse(entry, limitWidth = false), rs.getString("reason"), rs.getString("detail"), rs.getString("created_by"), rs.getString("created_at"))
                }.onFailure { log.warn("bo_ip_block 의 읽을 수 없는 항목을 건너뛴다 — '{}'", entry) }
                    .getOrNull()
            }.list()
            .filterNotNull()

    /** 감사 기록과 함께 확정된 뒤에 사본을 다시 읽는다 — 트랜잭션 밖이면 바로 */
    fun refreshAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            refresh()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = refresh()
            },
        )
    }

    /** [ip] 를 막는 항목 — 없으면 null */
    fun blockedBy(ip: String): Blocked? = blocked.firstOrNull { it.rule.matches(ip) }

    fun isBlocked(ip: String): Boolean = blockedBy(ip) != null
}
