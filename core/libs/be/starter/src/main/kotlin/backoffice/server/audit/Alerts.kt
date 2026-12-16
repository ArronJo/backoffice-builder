package backoffice.server.audit

import backoffice.server.db.DbTime
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * 경보 — ① 서버 로그 ERROR 에 대괄호 코드로 시작하는 정해진 문구 ② owner 이상의 랜딩 화면 경고 (`bo_alert`)
 * (docs/09. 감사 로그/01. 요구사항.md §4-20 · §4-21). 대괄호 코드는 사내 로그 감시의 기준이라 바꾸지 않는다.
 * 같은 경보가 이어지는 동안 서버 로그는 10분에 한 번만 다시 찍는다.
 */
@Component
class Alerts(
    private val jdbc: JdbcClient,
) {
    enum class Code { AUDIT_CHAIN_STOPPED, AUDIT_CHAIN_DELAYED, AUDIT_CHAIN_BROKEN, AES_KEY_USAGE_HIGH }

    data class Alert(
        val code: String,
        val message: String,
        val raisedAt: String,
    )

    private val log = LoggerFactory.getLogger(Alerts::class.java)
    private val lastLogged = ConcurrentHashMap<Code, Long>()

    fun raise(
        code: Code,
        message: String,
    ) {
        val now = System.currentTimeMillis()
        val last = lastLogged[code]
        if (last == null || now - last >= RELOG_MS) {
            log.error("[{}] {}", code.name, message)
            lastLogged[code] = now
        }
        jdbc
            .sql("INSERT INTO bo_alert (code, message, raised_at) VALUES (?, ?, ${DbTime.NOW}) ON CONFLICT(code) DO UPDATE SET message = excluded.message")
            .params(code.name, message)
            .update()
    }

    fun clear(code: Code) {
        lastLogged.remove(code)
        jdbc.sql("DELETE FROM bo_alert WHERE code = ?").param(code.name).update()
    }

    fun active(): List<Alert> =
        jdbc
            .sql("SELECT code, message, raised_at FROM bo_alert ORDER BY raised_at")
            .query { rs, _ -> Alert(rs.getString(1), rs.getString(2), rs.getString(3)) }
            .list()

    companion object {
        private const val RELOG_MS = 10 * 60 * 1000L
    }
}
