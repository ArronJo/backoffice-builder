package backoffice.server.system

import backoffice.server.db.DbTime
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 시스템 설정 켜기 · 끄기 (docs/16. 화면.md §1-38) — DB(bo_system_setting) 가 원본, 서버는 사본을 들고 10초마다 다시 읽는다.
 * 요청마다 DB 를 읽지 않는다 — 해외 IP 차단은 모든 요청이 본다. DB 를 읽지 못하면 마지막 사본을 그대로 쓴다.
 */
@Component
class SystemSettings(
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(SystemSettings::class.java)

    /** 켜고 끄는 것 — 이름은 DB 의 name. [defaultOn] 은 처음 값이자 DB 에 줄이 없을 때의 값 (V16 의 INSERT 와 같아야 한다, 사용자 결정 2026-11-26) */
    enum class Switch(
        val key: String,
        val defaultOn: Boolean,
    ) {
        /** 로그인 화면의 회원 가입 (docs/06. 사용자 관리.md §5) */
        SIGNUP("signup", false),

        /** IP 차단 묶음 전체 — 꺼져 있으면 해외 IP 차단 · 직접 등록한 차단 모두 적용하지 않는다 (docs/01. 접근 통제.md §1-10, 사용자 결정 2026-11-30) */
        IP_BLOCK("ip-block", false),

        /** 해외 IP 차단 — IP 차단의 부가 기능. 한국이 아니라고 확인된 IP 를 막는다 (docs/01. 접근 통제.md §1-9) */
        FOREIGN_BLOCK("foreign-block", false),
        ;

        companion object {
            fun of(key: String): Switch? = entries.firstOrNull { it.key == key }
        }
    }

    data class Value(
        val enabled: Boolean,
        val updatedBy: String,
        val updatedAt: String,
    )

    @Volatile
    private var values: Map<Switch, Value> = emptyMap()

    init {
        refresh()
    }

    @Scheduled(fixedDelay = REFRESH_MILLIS, initialDelay = REFRESH_MILLIS)
    fun refresh() {
        try {
            values =
                jdbc
                    .sql("SELECT name, enabled, updated_by, updated_at FROM bo_system_setting")
                    .query { rs, _ -> Switch.of(rs.getString(1))?.let { it to Value(rs.getInt(2) == 1, rs.getString(3), rs.getString(4)) } }
                    .list()
                    .filterNotNull()
                    .toMap()
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log.warn("시스템 설정(bo_system_setting)을 읽지 못해 마지막으로 읽은 값을 그대로 쓴다 — {}", e.toString())
        }
    }

    /** 켜져 있나 — 줄이 없으면 기본값 */
    fun on(s: Switch): Boolean = values[s]?.enabled ?: s.defaultOn

    fun all(): Map<Switch, Value> = Switch.entries.associateWith { values[it] ?: Value(it.defaultOn, "system", "") }

    /** 바꾼다 — 이 서버는 바로, 다른 서버는 10초 안에 */
    fun set(
        s: Switch,
        enabled: Boolean,
        by: String,
    ) {
        jdbc
            .sql(
                "INSERT INTO bo_system_setting (name, enabled, updated_by, updated_at) VALUES (?, ?, ?, ${DbTime.NOW}) " +
                    "ON CONFLICT(name) DO UPDATE SET enabled = excluded.enabled, updated_by = excluded.updated_by, updated_at = excluded.updated_at",
            ).params(s.key, if (enabled) 1 else 0, by)
            .update()
        // 이 서버의 사본은 바로 바꾼다 — 같은 요청의 응답이 새 값을 보이게. 트랜잭션이 끝나면(되돌려도) DB 에서 다시 읽는다
        values = values + (s to Value(enabled, by, values[s]?.updatedAt.orEmpty()))
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            refresh()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) = refresh()
            },
        )
    }

    companion object {
        const val REFRESH_MILLIS = 10_000L
    }
}
