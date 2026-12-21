package backoffice.server.account

import backoffice.crypto.Randoms
import backoffice.crypto.password.PasswordHasher
import backoffice.server.auth.AuthController
import backoffice.server.auth.Envelopes
import backoffice.server.auth.MinRole
import backoffice.server.auth.PasswordRule
import backoffice.server.auth.Role
import backoffice.server.db.DbTime
import backoffice.server.db.args
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 잠금 해제 요청 (docs/03. 로그인.md §2-8-1) — 잠긴 계정의 주인이 로그인 화면에서 비밀번호를 넣어 요청하고, owner 이상이 결재 메뉴에서 승인 · 반려한다.
 * 요청 API 는 인증 예외다(docs/02. API 규칙.md §6-5-9). 응답은 언제나 같다 — 비밀번호가 맞는지 · ID 가 있는지 · 잠겼는지 · 이미 요청했는지 알 수 없게.
 * 승인은 사용자 관리의 잠금 해제(UsersController.unlock)를 그대로 부른다 — 등급 규칙 · 감사 기록(ACCOUNT_UNLOCK) · 실패 횟수 · 미사용 기준 시각이 같다.
 */
@RestController
class UnlockRequestController(
    private val jdbc: JdbcClient,
    private val accounts: Accounts,
    private val hasher: PasswordHasher,
    private val envelopes: Envelopes,
    private val users: UsersController,
) {
    /** 없는 ID 에도 비밀번호 검증 한 번만큼 시간을 쓴다 (docs/03. 로그인.md §2-7-1) */
    private val dummyHash: String by lazy { hasher.hash(Randoms.tempPassword()) }

    data class Review(
        val id: String,
        val loginId: String,
        val requestedIp: String,
        val requestedAt: String,
        val status: String,
        val reviewer: String?,
        val reviewedAt: String?,
        val rejectReason: String?,
        /** 지금의 잠금 사유 — FAILED · DORMANT · ADMIN */
        val lockedReason: String?,
        /** 보는 사람이 승인 · 반려할 수 있다 — 자기보다 낮은 등급만 (docs/05. 계정 그룹.md §3-6) */
        val approvable: Boolean,
    )

    data class Approve(
        val id: String = "",
    )

    data class Reject(
        val id: String = "",
        val reason: String = "",
    )

    /**
     * 잠금 해제 요청 — 로그인 없이. 본문은 로그인과 같다(ID + 비밀번호 봉투).
     * 줄은 계정이 있고 · 잠겼고 · 비밀번호가 맞고 · 대기 중인 요청이 없을 때만 생긴다. 틀린 비밀번호는 실패 횟수에 세지 않는다 — 이미 잠긴 계정이고, 응답이 같아 대입에 쓸 수 없다
     */
    @BackofficeApi(public = true, action = ACTION_REQUEST)
    @PostMapping(PATH)
    fun request(
        @RequestBody body: AuthController.LoginRequest,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        // "누가" 는 접속 IP, 형식이 틀린 ID 는 `<ID 형식 아님>` 으로 남긴다 — 로그인과 같다 (docs/09. 감사 로그/02. 레코드.md §1-2-1 · §1-2-2)
        ctx.actor = ctx.clientIp
        val id = PasswordRule.normalizeId(body.loginId)
        ctx.requestBody = body.copy(loginId = if (PasswordRule.idViolation(body.loginId) != null) AuthController.NOT_AN_ID else id)
        val password = envelopes.open(body.sealed, PATH)["password"].orEmpty()
        expire()
        // ASCII 밖 글자는 ID 로 받지 않는다 (로그인과 같은 이유)
        val account = if (id.isEmpty() || body.loginId.any { it.code > ASCII_MAX }) null else accounts.find(id)
        // 해시 확인은 언제나 한 번 — 응답 시간으로 ID 가 있는지 알아내지 못하게
        val match = hasher.verify(password, account?.passwordHash ?: dummyHash) == PasswordHasher.Verdict.MATCH
        if (match && account != null && requestable(account)) {
            // 대기 줄은 계정마다 하나 — 고유 색인(V31)이 동시에 온 요청도 막는다
            jdbc
                .sql("INSERT OR IGNORE INTO bo_unlock_request (login_id, requested_ip, requested_at, status) VALUES (?, ?, ${DbTime.NOW}, 'PENDING')")
                .args(id, ctx.clientIp)
                .update()
        }
        return mapOf("message" to DONE)
    }

    /** 결재 메뉴의 잠금 해제 요청 — 대기 전부와 최근 30일 처리 내역 */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/unlock/requests")
    fun requests(req: HttpServletRequest): List<Review> {
        val ctx = RequestContext.of(req)
        expire()
        return jdbc
            .sql(
                "SELECT r.id, r.login_id, r.requested_ip, r.requested_at, r.status, r.reviewer, r.reviewed_at, r.reject_reason, a.locked_reason, a.role " +
                    "FROM bo_unlock_request r LEFT JOIN bo_account a ON a.login_id = r.login_id " +
                    "WHERE r.status = 'PENDING' OR r.reviewed_at > ${DbTime.minusDays(RECENT_DAYS)} " +
                    "ORDER BY r.status = 'PENDING' DESC, r.id DESC LIMIT ?",
            ).args(LIMIT)
            .query { rs, _ ->
                val role = rs.getString(10)?.let { r -> runCatching { Role.valueOf(r) }.getOrNull() }
                val pending = rs.getString(5) == "PENDING"
                Review(
                    rs.getLong(1).toString(),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getString(8),
                    rs.getString(9),
                    pending && role != null && ctx.role?.outranks(role) == true && rs.getString(2) != ctx.actor,
                )
            }.list()
    }

    /** 승인 — 사용자 관리의 잠금 해제와 같다. 감사 기록은 `ACCOUNT_UNLOCK` 에 요청 번호(`unlockRequest`)를 더한다 */
    @BackofficeApi(minRole = [MinRole.OWNER], action = AccountLocks.UNLOCK)
    @PostMapping("/api/unlock/requests/approve")
    fun approve(
        @RequestBody body: Approve,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val row = pending(body.id)
        ctx.requestBody = linkedMapOf("id" to row.first.toString(), "loginId" to row.second)
        // 등급 확인을 먼저 — 승인으로 표시한 뒤 거절되지 않게
        users.target(ctx, row.second)
        decide(row.first, "APPROVED", ctx.actor, null)
        users.unlock(ctx, row.second, mapOf("unlockRequest" to row.first.toString()))
        return mapOf("message" to "${row.second} 의 잠금을 풀었습니다.")
    }

    /** 반려 — 사유를 남긴다. 승인과 같은 등급 규칙 */
    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION_REJECT)
    @PostMapping("/api/unlock/requests/reject")
    fun reject(
        @RequestBody body: Reject,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val row = pending(body.id)
        val reason = body.reason.trim()
        if (!backoffice.server.web.Visible
                .has(reason) || reason.codePointCount(0, reason.length) > MAX_REASON
        ) {
            throw ApiException.invalid("반려 사유를 1 ~ ${MAX_REASON}자로 입력하세요.")
        }
        ctx.requestBody = linkedMapOf("id" to row.first.toString(), "loginId" to row.second, "reason" to reason)
        users.target(ctx, row.second)
        decide(row.first, "REJECTED", ctx.actor, reason)
        return mapOf("message" to "${row.second} 의 잠금 해제 요청을 반려했습니다.")
    }

    /** 요청을 받을 계정 — 잠겼고 primary-owner 재설정 대기가 아니다. primary-owner 는 결재로 풀 사람이 없어 비상 도구로 푼다 (docs/05. 계정 그룹.md §3-2-2) */
    private fun requestable(a: Account) = a.lockedReason != null && !a.resetPending && a.role != Role.PRIMARY_OWNER

    /** 대기 중인 요청 — (번호, ID) */
    private fun pending(raw: String): Pair<Long, String> {
        expire()
        val id = raw.toLongOrNull() ?: throw ApiException.invalid("요청 번호가 올바르지 않습니다.")
        return jdbc
            .sql("SELECT id, login_id FROM bo_unlock_request WHERE id = ? AND status = 'PENDING'")
            .args(id)
            .query { rs, _ -> rs.getLong(1) to rs.getString(2) }
            .optional()
            .orElseThrow { ApiException.notFound("대기 중인 잠금 해제 요청이 아닙니다.") }
    }

    private fun decide(
        id: Long,
        status: String,
        reviewer: String,
        rejectReason: String?,
    ) {
        jdbc
            .sql("UPDATE bo_unlock_request SET status = ?, reviewer = ?, reviewed_at = ${DbTime.NOW}, reject_reason = ? WHERE id = ? AND status = 'PENDING'")
            .args(status, reviewer, rejectReason, id)
            .update()
    }

    /** [EXPIRE_DAYS] 일 넘게 대기한 요청을 만료로 닫는다 — 요청 · 조회 · 결재 때마다 */
    private fun expire() {
        jdbc
            .sql("UPDATE bo_unlock_request SET status = 'EXPIRED', reviewed_at = ${DbTime.NOW} WHERE status = 'PENDING' AND requested_at < ${DbTime.minusDays(EXPIRE_DAYS)}")
            .update()
    }

    companion object {
        const val PATH = "/api/auth/unlock-request"
        const val ACTION_REQUEST = "UNLOCK_REQUEST"
        const val ACTION_REJECT = "UNLOCK_REJECT"

        /** 이 날수 안에 처리되지 않으면 만료 — 가입 요청과 같다 */
        const val EXPIRE_DAYS = SignupController.EXPIRE_DAYS
        private const val RECENT_DAYS = 30L
        private const val LIMIT = 200
        private const val MAX_REASON = 200
        private const val ASCII_MAX = 0x7F

        /** 요청 결과 — 비밀번호 · ID · 잠김 · 중복과 상관없이 같다 */
        const val DONE = "요청을 접수했습니다. 관리자가 확인하면 로그인할 수 있습니다."
    }
}
