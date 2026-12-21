package backoffice.server.account

import backoffice.crypto.Randoms
import backoffice.crypto.password.PasswordHasher
import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.access.IpPrefix
import backoffice.server.auth.AuthController
import backoffice.server.auth.Envelopes
import backoffice.server.auth.MinRole
import backoffice.server.auth.PasswordConfirm
import backoffice.server.auth.PasswordRule
import backoffice.server.auth.Role
import backoffice.server.config.BackofficeProperties
import backoffice.server.db.DbTime
import backoffice.server.db.args
import backoffice.server.system.SystemSettings
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.PiiAlso
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import jakarta.servlet.http.HttpServletRequest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 가입 요청 (docs/06. 사용자 관리.md §5) — 로그인 화면에서 누구나 요청을 남기고, primary-owner 가 결재 메뉴에서 승인 · 반려한다.
 * 승인하면 계정을 만들고 임시 비밀번호를 승인한 사람에게 한 번 보여 준다 — 요청에는 비밀번호가 없다.
 * 요청 API 는 인증 예외다(docs/02. API 규칙.md §6-5-8). 그래서 결과 문구로 ID 가 있는지 · 이미 요청했는지를 알 수 없게 한다.
 * owner 이상이 사용자 관리에서 직접 만드는 길(UsersController.create)도 그대로 있다 (사용자 결정, 2026-11-26).
 */
@RestController
class SignupController(
    private val jdbc: JdbcClient,
    private val accounts: Accounts,
    private val hasher: PasswordHasher,
    private val envelopes: Envelopes,
    private val passwordConfirm: PasswordConfirm,
    private val props: BackofficeProperties,
    private val settings: SystemSettings,
) {
    /**
     * 가입 요청 본문 — ID 만 그대로, 사번 · 이름 · 부서 코드 · 요청 사유는 봉투([sealed], ML-KEM-1024 + AES-256-GCM)에 넣어 보낸다 (docs/06. 사용자 관리.md §5-8).
     * ID 를 봉투 밖에 두는 것은 로그인과 같다 — 같은 요청 거절(docs/02. API 규칙.md §4-4)이 봉투를 비교에서 빼므로, 봉투만 있으면 같은 IP 의 다른 요청이 같은 요청으로 보인다.
     */
    @PiiAlso(SignupRequest::class)
    data class SignupBody(
        val loginId: String = "",
        val sealed: Sealed? = null,
    )

    /** 봉투를 연 뒤의 요청 — 감사 기록에는 이것을 남긴다(이름은 가려서) */
    data class SignupRequest(
        val loginId: String = "",
        val employeeNo: String = "",
        @Pii(PiiType.NAME_KO) val name: String = "",
        val deptCode: String = "",
        val reason: String = "",
    )

    data class Review(
        val id: String,
        val loginId: String,
        @Pii(PiiType.NAME_KO) val name: String,
        val employeeNo: String,
        val deptCode: String,
        val reason: String,
        val requestedIp: String,
        val requestedAt: String,
        val status: String,
        val role: String?,
        val reviewer: String?,
        val reviewedAt: String?,
        val rejectReason: String?,
        /** 같은 ID 의 계정이 이미 있다 — 승인할 수 없다 */
        val taken: Boolean,
    )

    data class Approve(
        val id: String = "",
        val role: String = "USER",
        val sealed: Sealed? = null,
    )

    data class Reject(
        val id: String = "",
        val reason: String = "",
        val sealed: Sealed? = null,
        /** 같은 IP 에서 온 대기 요청을 함께 반려한다 (보안 스캔, 2026-12-11) */
        val sameIp: Boolean = false,
    )

    data class Approved(
        val message: String,
        val loginId: String,
        val tempPassword: String,
    )

    /** 가입 요청 — 로그인 없이. 결과 문구는 언제나 같다(형식 오류 · 한도 초과만 다르다) */
    @BackofficeApi(public = true, action = ACTION_REQUEST)
    @PostMapping(PATH)
    fun request(
        @RequestBody sent: SignupBody,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        // "누가" 는 접속 IP — 요청한 ID 의 주인임은 아직 모른다 (docs/09. 감사 로그/02. 레코드.md §1-2-1)
        ctx.actor = ctx.clientIp
        // 형식이 틀린 ID 는 기록에 `<ID 형식 아님>` 으로 남긴다 — ID 칸에 비밀번호를 친 실수가 지울 수 없는 기록에 남지 않게 (로그인 · 최초 등록과 같다, 레코드 §1-2-2)
        val shownId = if (PasswordRule.idViolation(sent.loginId) != null) AuthController.NOT_AN_ID else sent.loginId
        ctx.requestBody = sent.copy(loginId = shownId)
        // 시스템 설정에서 꺼 두면 받지 않는다 — 로그인 화면에도 버튼이 보이지 않는다 (docs/16. 화면.md §1-38)
        if (!settings.on(SystemSettings.Switch.SIGNUP)) throw ApiException(403, "SIGNUP_CLOSED", "지금은 회원 가입을 받지 않습니다. 관리자에게 문의하세요.", "DENIED")
        val v = envelopes.open(sent.sealed, PATH)
        val body = SignupRequest(sent.loginId, v["employeeNo"].orEmpty(), v["name"].orEmpty(), v["deptCode"].orEmpty(), v["reason"].orEmpty())
        // 감사 기록에는 봉투(<비밀번호>) 대신 연 내용을 남긴다 — 이름은 @Pii 로 가려진다
        ctx.requestBody = body.copy(loginId = shownId)
        PasswordRule.newIdViolation(body.loginId)?.let { throw ApiException.invalid(it) }
        val employeeNo = body.employeeNo.trim()
        val name = body.name.trim()
        val deptCode = body.deptCode.trim()
        val reason = body.reason.trim()
        if (listOf(employeeNo, name, deptCode, reason).any {
                !backoffice.server.web.Visible
                    .has(it)
            }
        ) {
            throw ApiException.invalid("ID · 이름 · 사번 · 부서 코드 · 요청 사유를 모두 입력하세요.")
        }
        if (employeeNo.length > MAX_CODE || deptCode.length > MAX_CODE) throw ApiException.invalid("사번 · 부서 코드는 ${MAX_CODE}자 이하로 입력하세요.")
        if (name.codePointCount(0, name.length) > MAX_NAME) throw ApiException.invalid("이름은 ${MAX_NAME}자 이하로 입력하세요.")
        if (reason.codePointCount(0, reason.length) > MAX_REASON) throw ApiException.invalid("요청 사유는 ${MAX_REASON}자 이하로 입력하세요.")
        if (deptCode.equals(Account.PRIMARY_OWNER_DEPT, ignoreCase = true)) throw ApiException.invalid("쓸 수 없는 부서 코드입니다.")
        expire()
        val id = PasswordRule.normalizeId(body.loginId)
        // 대기 상한은 ID 를 보기 전에 확인한다 — 가득 찼을 때 있는 ID 와 없는 ID 의 응답이 달라지면 ID 가 있는지 알아낼 수 있다
        val waiting = jdbc.sql("SELECT COUNT(*) FROM bo_signup_request WHERE status = 'PENDING'").query(Long::class.java).single()
        // 한 IP 의 대기는 MAX_PENDING_PER_IP 건까지 — 한 사람이 대기를 다 채워 다른 사람의 가입을 막지 못하게. ID 와 무관하게 세므로 ID 가 있는지 드러나지 않는다 (보안 스캔, 2026-12-11).
        // IPv6 는 자동 차단 · 요청 횟수 제한과 같이 /64 대역째 센다 — 대역 안에서 주소만 바꿔 상한을 피하지 못하게 (보안 스캔 F13, 2026-12-21)
        val mine =
            sameSource(
                jdbc
                    .sql("SELECT requested_ip FROM bo_signup_request WHERE status = 'PENDING'")
                    .query(String::class.java)
                    .list()
                    .filterNotNull(),
                ctx.clientIp,
            )
        if (waiting >= MAX_PENDING || mine >= MAX_PENDING_PER_IP) throw ApiException.invalid("지금은 가입 요청을 받을 수 없습니다. 관리자에게 문의하세요.")
        // 이미 있는 ID · 대기 중인 ID 의 요청도 똑같이 쌓는다 — 쌓지 않으면 대기 수(상한 MAX_PENDING)가 달라져
        // 상한에 닿는지로 ID 가 있는지 알아낼 수 있다. 있는 ID 는 승인에서 막히고 결재자가 반려한다 (docs/06. 사용자 관리.md §5-2)
        jdbc
            .sql(
                "INSERT INTO bo_signup_request (login_id, employee_no, name, dept_code, reason, requested_ip, requested_at, status) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ${DbTime.NOW}, 'PENDING')",
            ).args(id, employeeNo, name, deptCode, reason, ctx.clientIp)
            .update()
        return mapOf("message" to DONE)
    }

    /** 결재 메뉴의 가입 요청 — 대기 전부와 최근 30일 처리 내역 */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/api/signup/requests")
    fun requests(): List<Review> {
        expire()
        return jdbc
            .sql(
                "SELECT r.id, r.login_id, r.name, r.employee_no, r.dept_code, r.reason, r.requested_ip, r.requested_at, r.status, r.role, " +
                    "r.reviewer, r.reviewed_at, r.reject_reason, EXISTS (SELECT 1 FROM bo_account a WHERE a.login_id = r.login_id) " +
                    "FROM bo_signup_request r WHERE r.status = 'PENDING' OR r.reviewed_at > ${DbTime.minusDays(RECENT_DAYS)} " +
                    "ORDER BY r.status = 'PENDING' DESC, r.id DESC LIMIT ?",
            ).args(LIMIT)
            .query { rs, _ ->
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
                    rs.getString(10),
                    rs.getString(11),
                    rs.getString(12),
                    rs.getString(13),
                    rs.getBoolean(14),
                )
            }.list()
    }

    /** 승인 — 비밀번호를 다시 묻고, 계정을 만들고, 임시 비밀번호를 한 번만 돌려준다 (평문은 응답 외의 곳에 남기지 않는다) */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_APPROVE)
    @PostMapping("/api/signup/requests/approve")
    fun approve(
        @RequestBody body: Approve,
        req: HttpServletRequest,
    ): Approved {
        val ctx = RequestContext.of(req)
        val row = pending(body.id)
        val role = runCatching { Role.valueOf(body.role) }.getOrNull()?.takeIf { it != Role.PRIMARY_OWNER } ?: throw ApiException.invalid("고를 수 없는 등급입니다.")
        ctx.requestBody = linkedMapOf("id" to row.id.toString(), "loginId" to row.loginId, "role" to role.name)
        passwordConfirm.check(ctx, envelopes.open(body.sealed, "/api/signup/requests/approve")["password"].orEmpty())
        if (accounts.find(row.loginId) != null) throw ApiException.invalid("이미 있는 ID 입니다. 반려하세요.")
        val temp = Randoms.tempPassword()
        try {
            accounts.insert(row.loginId, hasher.hash(temp), role, row.employeeNo, row.name, row.deptCode, ctx.actor, props.login.tempPasswordHours)
        } catch (_: DataIntegrityViolationException) {
            throw ApiException.invalid("이미 있는 ID 입니다. 반려하세요.")
        }
        decide(row.id, "APPROVED", ctx.actor, role.name, null)
        ctx.account = accounts.find(row.loginId)?.snapshot()
        return Approved("${row.loginId} 의 가입을 승인했습니다. 임시 비밀번호를 신청자에게 전해 주세요.", row.loginId, temp)
    }

    /** 반려 — 비밀번호를 다시 묻고 사유를 남긴다 */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_REJECT)
    @PostMapping("/api/signup/requests/reject")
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
        ctx.requestBody = linkedMapOf("id" to row.id.toString(), "loginId" to row.loginId, "reason" to reason)
        passwordConfirm.check(ctx, envelopes.open(body.sealed, "/api/signup/requests/reject")["password"].orEmpty())
        decide(row.id, "REJECTED", ctx.actor, null, reason)
        if (!body.sameIp) return mapOf("message" to "${row.loginId} 의 가입 요청을 반려했습니다.")
        // 같은 IP 의 나머지 대기 요청 — 한 번에 반려하고 반려한 요청 번호를 기록에 남긴다
        val ip =
            jdbc
                .sql("SELECT requested_ip FROM bo_signup_request WHERE id = ?")
                .param(row.id)
                .query(String::class.java)
                .single()
        val others =
            jdbc
                .sql("SELECT id FROM bo_signup_request WHERE status = 'PENDING' AND requested_ip = ? ORDER BY id")
                .param(ip)
                .query(Long::class.java)
                .list()
                .filterNotNull()
        others.forEach { decide(it, "REJECTED", ctx.actor, null, reason) }
        ctx.requestBody = linkedMapOf("id" to row.id.toString(), "loginId" to row.loginId, "reason" to reason, "sameIp" to ip, "alsoRejected" to others.joinToString(","))
        return mapOf("message" to "${row.loginId} 와 같은 IP 의 가입 요청 ${others.size + 1}건을 반려했습니다.")
    }

    private data class Pending(
        val id: Long,
        val loginId: String,
        val employeeNo: String,
        val name: String,
        val deptCode: String,
    )

    private fun pending(raw: String): Pending {
        expire()
        val id = raw.toLongOrNull() ?: throw ApiException.invalid("요청 번호가 올바르지 않습니다.")
        return jdbc
            .sql("SELECT id, login_id, employee_no, name, dept_code FROM bo_signup_request WHERE id = ? AND status = 'PENDING'")
            .args(id)
            .query { rs, _ -> Pending(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)) }
            .optional()
            .orElseThrow { ApiException.notFound("대기 중인 가입 요청이 아닙니다.") }
    }

    private fun decide(
        id: Long,
        status: String,
        reviewer: String,
        role: String?,
        rejectReason: String?,
    ) {
        jdbc
            .sql("UPDATE bo_signup_request SET status = ?, reviewer = ?, reviewed_at = ${DbTime.NOW}, role = ?, reject_reason = ? WHERE id = ? AND status = 'PENDING'")
            .args(status, reviewer, role, rejectReason, id)
            .update()
    }

    /** [EXPIRE_DAYS] 일 넘게 대기한 요청을 만료로 닫는다 — 요청 · 조회 · 결재 때마다 */
    private fun expire() {
        jdbc
            .sql("UPDATE bo_signup_request SET status = 'EXPIRED', reviewed_at = ${DbTime.NOW} WHERE status = 'PENDING' AND requested_at < ${DbTime.minusDays(EXPIRE_DAYS)}")
            .update()
    }

    companion object {
        /** 대기 요청 주소 가운데 [ip] 와 같은 출처(IPv4 주소 · IPv6 /64)의 수 */
        internal fun sameSource(
            pendingIps: List<String>,
            ip: String,
        ): Long = IpPrefix.key(ip).let { k -> pendingIps.count { IpPrefix.key(it) == k }.toLong() }

        const val PATH = "/api/auth/signup"
        const val ACTION_REQUEST = "SIGNUP_REQUEST"
        const val ACTION_APPROVE = "SIGNUP_APPROVE"
        const val ACTION_REJECT = "SIGNUP_REJECT"

        /** 대기 요청 상한 — 넘으면 새 요청을 받지 않는다 (사용자 결정, 2026-11-26) */
        const val MAX_PENDING = 100L

        /** 한 IP 의 대기 가입 요청 상한 (사용자 결정, 2026-12-11) */
        const val MAX_PENDING_PER_IP = 5L

        /** 이 날수 안에 처리되지 않으면 만료 (사용자 결정, 2026-11-26) */
        const val EXPIRE_DAYS = 7L
        private const val RECENT_DAYS = 30L
        private const val LIMIT = 200
        private const val MAX_NAME = 40
        private const val MAX_CODE = 20
        private const val MAX_REASON = 200

        /** 요청 결과 — ID 가 있든 없든 · 이미 요청했든 같다 */
        const val DONE = "가입 요청을 받았습니다. primary-owner 가 승인하면 관리자가 임시 비밀번호를 알려 드립니다."
    }
}
