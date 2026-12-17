package backoffice.server.attachment

import backoffice.server.db.DbTime
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 첨부 형식 켜기 · 끄기 (docs/21. 파일 저장.md §4-8) — 시스템 설정 표(bo_system_setting)에 `upload-type:<확장자>` 이름으로 둔다.
 * 줄이 없으면 [UploadType.defaultOn]. 서버는 사본을 들고 10초마다 다시 읽는다 (시스템 설정과 같은 방식).
 */
@Component
class UploadTypeSettings(
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(UploadTypeSettings::class.java)

    data class Value(
        val enabled: Boolean,
        val updatedBy: String,
        val updatedAt: String,
    )

    @Volatile
    private var values: Map<UploadType, Value> = emptyMap()

    init {
        refresh()
    }

    @Scheduled(fixedDelay = REFRESH_MILLIS, initialDelay = REFRESH_MILLIS)
    fun refresh() {
        try {
            values =
                jdbc
                    .sql("SELECT name, enabled, updated_by, updated_at FROM bo_system_setting WHERE name LIKE '$PREFIX%'")
                    .query { rs, _ -> UploadType.ofKey(rs.getString(1).removePrefix(PREFIX))?.let { it to Value(rs.getInt(2) == 1, rs.getString(3), rs.getString(4)) } }
                    .list()
                    .filterNotNull()
                    .toMap()
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log.warn("첨부 형식 설정(bo_system_setting)을 읽지 못해 마지막으로 읽은 값을 그대로 쓴다 — {}", e.toString())
        }
    }

    /** 지금 받는 형식 */
    fun enabled(): Set<UploadType> = UploadType.entries.filterTo(LinkedHashSet()) { values[it]?.enabled ?: it.defaultOn }

    fun all(): Map<UploadType, Value> = UploadType.entries.associateWith { values[it] ?: Value(it.defaultOn, "system", "") }

    fun on(t: UploadType): Boolean = values[t]?.enabled ?: t.defaultOn

    fun set(
        t: UploadType,
        enabled: Boolean,
        by: String,
    ) {
        jdbc
            .sql(
                "INSERT INTO bo_system_setting (name, enabled, updated_by, updated_at) VALUES (?, ?, ?, ${DbTime.NOW}) " +
                    "ON CONFLICT(name) DO UPDATE SET enabled = excluded.enabled, updated_by = excluded.updated_by, updated_at = excluded.updated_at",
            ).params(PREFIX + t.key, if (enabled) 1 else 0, by)
            .update()
        values = values + (t to Value(enabled, by, values[t]?.updatedAt.orEmpty()))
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
        const val PREFIX = "upload-type:"
        const val REFRESH_MILLIS = 10_000L
    }
}
