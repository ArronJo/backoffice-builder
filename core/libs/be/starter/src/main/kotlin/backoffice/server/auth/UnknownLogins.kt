package backoffice.server.auth

import backoffice.server.account.Account
import backoffice.server.db.DbTime
import org.springframework.jdbc.core.simple.JdbcClient

/**
 * backoffice 에 계정이 없는 ID(AD 등)의 실패 횟수 · 막힘 — `bo_unknown_login` (docs/03. 로그인.md §2-9).
 * 로그인과 AD 세션의 비밀번호 다시 확인이 함께 쓴다 — 두 곳의 실패를 합산한다
 */
internal object UnknownLogins {
    /** 막힌 ID 인가 */
    fun blocked(
        jdbc: JdbcClient,
        id: String,
    ): Boolean =
        jdbc
            .sql("SELECT COUNT(*) FROM bo_unknown_login WHERE login_id = ? AND blocked_at IS NOT NULL")
            .param(id)
            .query(Int::class.java)
            .single() > 0

    /** 실패를 하나 올리고 기준에 닿으면 막는다. @return 올린 뒤의 실패 횟수 */
    fun recordFailure(
        jdbc: JdbcClient,
        id: String,
    ): Int {
        jdbc
            .sql(
                "INSERT INTO bo_unknown_login (login_id, failed_count, updated_at) VALUES (?, 1, ${DbTime.NOW}) " +
                    "ON CONFLICT(login_id) DO UPDATE SET failed_count = failed_count + 1, updated_at = excluded.updated_at",
            ).param(id)
            .update()
        jdbc
            .sql("UPDATE bo_unknown_login SET blocked_at = ${DbTime.NOW} WHERE login_id = ? AND failed_count >= ? AND blocked_at IS NULL")
            .params(id, Account.MAX_FAILURES)
            .update()
        return jdbc
            .sql("SELECT failed_count FROM bo_unknown_login WHERE login_id = ?")
            .param(id)
            .query(Int::class.java)
            .single()
    }

    /** 성공하면 지운다 */
    fun clear(
        jdbc: JdbcClient,
        id: String,
    ) {
        jdbc.sql("DELETE FROM bo_unknown_login WHERE login_id = ?").param(id).update()
    }
}
