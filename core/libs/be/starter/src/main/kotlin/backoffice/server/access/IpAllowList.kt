package backoffice.server.access

import backoffice.server.config.BackofficeProperties
import backoffice.server.web.IpRules
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * IP 허용 목록 = 설정 파일의 기본 목록 ∪ 화면에서 더한 목록(`bo_ip_allow`) (docs/01. 접근 통제.md §1-5).
 * - 기본 목록은 기동 때 한 번 읽는다. 틀린 항목이 있으면 기동을 막는다
 * - 화면 목록은 메모리에 사본을 두고, 이 서버에서 바꾼 직후와 10초마다 DB 에서 다시 읽는다 — 다른 서버의 변경도 10초 안에 반영된다
 * - DB 를 읽지 못하면 마지막으로 읽은 사본을 그대로 쓴다. 기본 목록은 언제나 허용한다
 */
@Component
class IpAllowList(
    props: BackofficeProperties,
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(IpAllowList::class.java)

    /** 화면에서 더한 항목 한 줄 */
    data class Added(
        val rule: IpRules.Rule,
        val memo: String,
        val createdBy: String,
        val createdAt: String,
    )

    val base: List<IpRules.Rule> =
        props.access.allow
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map(IpRules::config)

    @Volatile
    private var added: List<Added> = emptyList()

    init {
        refresh()
    }

    /** 10초마다 — 다른 서버에서 바꾼 것을 받는다 */
    @Scheduled(fixedDelay = REFRESH_MILLIS, initialDelay = REFRESH_MILLIS)
    fun refresh() {
        try {
            added = load()
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log.warn("접근 IP 목록(bo_ip_allow)을 읽지 못해 마지막으로 읽은 목록을 그대로 쓴다 — {}", e.toString())
        }
    }

    /** DB 의 화면 목록. 읽을 수 없는 줄은 건너뛴다(넣을 때 검사했으므로 손으로 고친 줄뿐이다) */
    fun load(): List<Added> =
        jdbc
            .sql("SELECT entry, memo, created_by, created_at FROM bo_ip_allow ORDER BY created_at, entry")
            .query { rs, _ ->
                val entry = rs.getString("entry")
                runCatching { Added(IpRules.parse(entry, limitWidth = false), rs.getString("memo"), rs.getString("created_by"), rs.getString("created_at")) }
                    .onFailure { log.warn("bo_ip_allow 의 읽을 수 없는 항목을 건너뛴다 — '{}'", entry) }
                    .getOrNull()
            }.list()
            .filterNotNull()

    /** 지금 사본 */
    fun added(): List<Added> = added

    /** 목록이 비어 있으면 모두 거절한다 (§1-4) */
    fun allowed(ip: String): Boolean = allowedBy(ip, added) != null

    /** [ip] 를 허용하는 첫 항목 — 기본 목록을 먼저 본다 */
    fun allowedBy(
        ip: String,
        screen: List<Added>,
    ): String? = base.firstOrNull { it.matches(ip) }?.entry ?: screen.firstOrNull { it.rule.matches(ip) }?.rule?.entry

    companion object {
        const val REFRESH_MILLIS = 10_000L
    }
}
