package backoffice.server.auth

import backoffice.crypto.Digests
import backoffice.crypto.Randoms
import backoffice.server.db.DbTime
import backoffice.server.db.args
import backoffice.server.web.RequestContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/** 세션 행 하나 (`bo_session`) */
data class SessionInfo(
    val idHash: ByteArray,
    val loginId: String,
    val kind: String,
    val role: Role,
    val employeeNo: String,
    val deptCode: String,
    val deptName: String?,
    val createdAt: String,
    val expiresAt: String,
    val absoluteAt: String,
    val ip: String,
) {
    val isAd: Boolean get() = kind == "AD"
}

/**
 * 서버 세션 — 번호(32바이트 난수, base64url 43자)의 SHA-384 를 DB 에 둔다 (2026-12-17 — 전: SHA-256. 배포할 때 옛 세션은 모두 끊긴다) (docs/03. 로그인.md §6-1 · §6-12 · §6-13).
 * 30분 유휴 · 로그인부터 6시간 최대, 연장은 둘 중 먼저 오는 쪽까지 (§6-4 · §6-16 · §6-17). 계정 하나에 세션 하나 (§6-19).
 * 끊긴 세션은 `bo_session_end` 에 사유를 남겨 다음 요청에서 안내한다 (§6-20 · §6-29).
 */
@Component
class Sessions(
    private val jdbc: JdbcClient,
) {
    enum class EndReason { OTHER_LOGIN, IDLE, ABSOLUTE, LOCKED, DELETED, ROLE_CHANGED, PASSWORD_RESET, AD_DISABLED, ADMIN, LOGOUT }

    fun hash(token: String): ByteArray? = Randoms.decodeToken(token)?.let(Digests::sha384)

    /** 쿠키의 번호로 세션을 찾는다 — 읽기만 한다 */
    fun resolve(token: String?): RequestContext.SessionState {
        val h = token?.let(::hash) ?: return RequestContext.SessionState.None
        val row =
            jdbc
                .sql(
                    "SELECT login_id, kind, role, employee_no, dept_code, dept_name, created_at, expires_at, absolute_at, ip, " +
                        "expires_at > ${DbTime.NOW}, absolute_at > ${DbTime.NOW} FROM bo_session WHERE id_hash = ?",
                ).param(h)
                .query { rs, _ ->
                    Triple(
                        SessionInfo(
                            h,
                            rs.getString(1),
                            rs.getString(2),
                            Role.valueOf(rs.getString(3)),
                            rs.getString(4),
                            rs.getString(5),
                            rs.getString(6),
                            rs.getString(7),
                            rs.getString(8),
                            rs.getString(9),
                            rs.getString(10),
                        ),
                        rs.getInt(11) == 1,
                        rs.getInt(12) == 1,
                    )
                }.optional()
                .orElse(null)
        if (row != null) {
            val (s, alive, absAlive) = row
            if (alive) return RequestContext.SessionState.Valid(s)
            val reason = if (!absAlive) EndReason.ABSOLUTE else EndReason.IDLE
            return RequestContext.SessionState.Ended(h, reason.name, null, null, stale = true)
        }
        return jdbc
            .sql("SELECT reason, new_at, new_ip FROM bo_session_end WHERE id_hash = ?")
            .param(h)
            .query { rs, _ -> RequestContext.SessionState.Ended(h, rs.getString(1), rs.getString(2), rs.getString(3), stale = false) }
            .optional()
            .map<RequestContext.SessionState> { it }
            .orElse(RequestContext.SessionState.None)
    }

    /** 유휴 · 최대 시간이 지난 세션 행을 지우고 사유를 남긴다 */
    fun expire(ended: RequestContext.SessionState.Ended) {
        if (!ended.stale) return
        if (jdbc.sql("DELETE FROM bo_session WHERE id_hash = ?").param(ended.idHash).update() > 0) recordEnd(ended.idHash, ended.reason, null, null)
    }

    /**
     * 로그인 성공 — 새 번호를 발급하고 그 계정의 이전 세션을 지운다 (§6-14 · §6-19).
     * @return 새 번호와, 끊긴 이전 세션이 있었는지
     */
    fun create(
        loginId: String,
        kind: String,
        role: Role,
        employeeNo: String,
        deptCode: String,
        deptName: String?,
        nameEnc: ByteArray?,
        ip: String,
    ): Pair<String, Boolean> {
        val old =
            jdbc
                .sql("SELECT id_hash FROM bo_session WHERE login_id = ?")
                .param(loginId)
                .query(ByteArray::class.java)
                .optional()
                .orElse(null)
        if (old != null) {
            jdbc.sql("DELETE FROM bo_session WHERE id_hash = ?").param(old).update()
            recordEnd(old, EndReason.OTHER_LOGIN.name, DbTime.NOW, ip)
        }
        val (token, raw) = Randoms.token()
        jdbc
            .sql(
                "INSERT INTO bo_session (id_hash, login_id, kind, role, employee_no, dept_code, dept_name, name_enc, created_at, last_used_at, " +
                    "expires_at, absolute_at, ip) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ${DbTime.NOW}, ${DbTime.NOW}, " +
                    "${DbTime.plusSeconds(IDLE_SECONDS)}, ${DbTime.plusSeconds(ABSOLUTE_SECONDS)}, ?)",
            ).args(Digests.sha384(raw), loginId, kind, role.name, employeeNo, deptCode, deptName, nameEnc, ip)
            .update()
        return token to (old != null)
    }

    /** 요청이 올 때마다 마지막 사용 시각을 갱신한다 — 상태 확인 API 는 부르지 않는다 (§6-4 · §6-8) */
    fun touch(idHash: ByteArray) {
        jdbc
            .sql(
                "UPDATE bo_session SET last_used_at = ${DbTime.NOW}, expires_at = MIN(${DbTime.plusSeconds(IDLE_SECONDS)}, absolute_at) WHERE id_hash = ?",
            ).param(idHash)
            .update()
    }

    /** 끊기기까지 남은 초 — 유휴 · 최대 중 먼저 끝나는 쪽 (§6-7 · §6-17). 최대 시간까지 남은 초도 함께 */
    fun remaining(idHash: ByteArray): Pair<Long, Long>? =
        jdbc
            .sql(
                "SELECT ${DbTime.secondsBetween(DbTime.NOW, "expires_at")}, ${DbTime.secondsBetween(DbTime.NOW, "absolute_at")} " +
                    "FROM bo_session WHERE id_hash = ?",
            ).param(idHash)
            .query { rs, _ -> maxOf(0L, rs.getLong(1)) to maxOf(0L, rs.getLong(2)) }
            .optional()
            .orElse(null)

    /** 본인 비밀번호 변경 — 끊지 않고 번호만 새로 준다 (§6-27) */
    fun rotate(idHash: ByteArray): String {
        val (token, raw) = Randoms.token()
        jdbc.sql("UPDATE bo_session SET id_hash = ? WHERE id_hash = ?").params(Digests.sha384(raw), idHash).update()
        return token
    }

    fun end(
        idHash: ByteArray,
        reason: EndReason,
    ): Boolean {
        val n = jdbc.sql("DELETE FROM bo_session WHERE id_hash = ?").param(idHash).update()
        if (n > 0 && reason != EndReason.LOGOUT) recordEnd(idHash, reason.name, null, null)
        return n > 0
    }

    /** 그 계정의 세션을 끊는다 (§6-26 강제 종료) — @return 끊은 세션이 있었는지 */
    fun endFor(
        loginId: String,
        reason: EndReason,
    ): Boolean {
        val h =
            jdbc
                .sql("SELECT id_hash FROM bo_session WHERE login_id = ?")
                .param(loginId)
                .query(ByteArray::class.java)
                .optional()
                .orElse(null) ?: return false
        return end(h, reason)
    }

    fun isOnline(loginId: String): Boolean =
        jdbc
            .sql("SELECT COUNT(*) FROM bo_session WHERE login_id = ? AND expires_at > ${DbTime.NOW}")
            .param(loginId)
            .query(Long::class.java)
            .single() > 0

    fun onlineIds(): Set<String> =
        jdbc
            .sql("SELECT login_id FROM bo_session WHERE expires_at > ${DbTime.NOW}")
            .query(String::class.java)
            .list()
            .filterNotNull()
            .toSet()

    private fun recordEnd(
        idHash: ByteArray,
        reason: String,
        newAtSql: String?,
        newIp: String?,
    ) {
        jdbc
            .sql(
                "INSERT INTO bo_session_end (id_hash, reason, new_at, new_ip, ended_at) VALUES (?, ?, ${newAtSql ?: "NULL"}, ?, ${DbTime.NOW}) " +
                    "ON CONFLICT(id_hash) DO UPDATE SET reason = excluded.reason, new_at = excluded.new_at, new_ip = excluded.new_ip",
            ).args(idHash, reason, newIp)
            .update()
    }

    companion object {
        /** 30분 유휴 (§6-4) */
        const val IDLE_SECONDS = 30L * 60

        /** 6시간 최대 (§6-16) */
        const val ABSOLUTE_SECONDS = 6L * 60 * 60
        const val COOKIE = "__Host-sid"

        /** Secure 를 끈 구성의 이름 — `__Host-` 접두어는 Secure 일 때만 브라우저가 받는다 (docs/03. 로그인.md §6-11-1) */
        const val COOKIE_PLAIN = "sid"
    }
}
