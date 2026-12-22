package backoffice.server.auth

import backoffice.crypto.Digests
import backoffice.crypto.Randoms
import backoffice.crypto.password.PasswordHasher
import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.account.Account
import backoffice.server.account.Accounts
import backoffice.server.db.DbTime
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 최초 실행 — primary-owner 등록 · CLI 가 표시한 재설정 (docs/05. 계정 그룹.md §2 · §3-2-1).
 * 서버가 기동할 때마다 primary-owner 가 없거나 재설정 대기면 등록용 임시번호를 새로 발급해 서버 로그로 낸다 (§2-3).
 * 임시번호는 8자리(영소 · 영대 · 숫자), 10분, 모두 합쳐 5회 (§2-6 ~ §2-8). 다 쓰면 서버를 다시 기동해야 새 번호가 나온다.
 */
@RestController
class Registration(
    private val jdbc: JdbcClient,
    private val accounts: Accounts,
    private val hasher: PasswordHasher,
    private val envelopes: Envelopes,
    private val sessions: Sessions,
) {
    private val log = LoggerFactory.getLogger(Registration::class.java)

    enum class Mode { REGISTER, RESET }

    fun mode(): Mode? {
        val po = accounts.primaryOwner() ?: return Mode.REGISTER
        return if (po.resetPending) Mode.RESET else null
    }

    @EventListener(ApplicationReadyEvent::class)
    @Transactional
    fun issueOnStartup() {
        val mode = mode() ?: return
        val code = Randoms.registrationCode()
        jdbc
            .sql(
                "INSERT INTO bo_registration_code (id, code_hash, expires_at, failures) VALUES (1, ?, ${DbTime.plusSeconds(CODE_SECONDS)}, 0) " +
                    "ON CONFLICT(id) DO UPDATE SET code_hash = excluded.code_hash, expires_at = excluded.expires_at, failures = 0",
            ).param(Digests.sha384(code.toByteArray()))
            .update()
        val what = if (mode == Mode.REGISTER) "최초 등록" else "primary-owner 재설정"
        log.info("{} 임시번호: {} (10분 동안 · 모두 합쳐 5회까지 — 다 쓰면 서버를 다시 기동한다)", what, code)
    }

    data class StatusResult(
        val mode: Mode?,
    )

    /** 등록 팝업을 띄울지 — primary-owner 가 없을 때만 (docs/05. 계정 그룹.md §2-2 · docs/16. 화면.md §1-1) */
    @BackofficeApi(public = true)
    @PostMapping("/api/auth/registration/status")
    fun status() = StatusResult(mode())

    data class RegisterRequest(
        val loginId: String = "",
        val employeeNo: String = "",
        @Pii(PiiType.NAME_KO) val name: String = "",
        val sealed: Sealed? = null,
    )

    data class ResetRequest(
        val sealed: Sealed? = null,
    )

    @BackofficeApi(public = true, action = "PRIMARY_OWNER_REGISTER")
    @PostMapping("/api/auth/registration")
    fun register(
        @RequestBody body: RegisterRequest,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val id = PasswordRule.normalizeId(body.loginId)
        // "누가" 는 접속 IP — 임시번호를 가진 사람이 등록할 뿐, 그 ID 의 주인임은 아직 모른다. 다른 계정으로 로그인된 브라우저여도 같다 (레코드 §1-2-1)
        ctx.actor = ctx.clientIp
        if (PasswordRule.idViolation(body.loginId) != null) ctx.requestBody = body.copy(loginId = AuthController.NOT_AN_ID)
        if (mode() != Mode.REGISTER) throw ApiException.denied("이미 등록되어 있습니다.")
        val secret = envelopes.open(body.sealed, "/api/auth/registration")
        checkCode(secret["code"].orEmpty(), ctx)
        PasswordRule.newIdViolation(body.loginId)?.let { throw ApiException.invalid(it) }
        if (!backoffice.server.web.Visible
                .has(body.employeeNo) ||
            !backoffice.server.web.Visible
                .has(body.name)
        ) {
            throw ApiException.invalid("사번과 이름을 입력하세요.")
        }
        backoffice.server.account.Account
            .checkLengths(body.employeeNo.trim(), body.name.trim(), "")
        val password = checkPassword(secret)
        accounts.insert(id, hasher.hash(password), Role.PRIMARY_OWNER, body.employeeNo.trim(), body.name.trim(), Account.PRIMARY_OWNER_DEPT, id, null)
        jdbc.sql("DELETE FROM bo_registration_code").update()
        ctx.account = accounts.find(id)!!.snapshot()
        return mapOf("message" to "등록되었습니다. 로그인하세요.")
    }

    /** CLI 가 표시한 primary-owner 의 새 비밀번호를 받는다 — 비밀번호 규칙 · 재사용 금지는 서버가 집행한다 (§3-2-1) */
    @BackofficeApi(public = true, action = "PRIMARY_OWNER_RESET")
    @PostMapping("/api/auth/registration/reset")
    fun reset(
        @RequestBody body: ResetRequest,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        if (mode() != Mode.RESET) throw ApiException.denied("재설정 대기 중이 아닙니다.")
        val po = accounts.primaryOwner()!!
        // "누가" 는 접속 IP — 임시번호를 가진 사람이 재설정할 뿐이다 (레코드 §1-2-1)
        ctx.actor = ctx.clientIp
        val secret = envelopes.open(body.sealed, "/api/auth/registration/reset")
        checkCode(secret["code"].orEmpty(), ctx)
        val password = checkPassword(secret)
        PasswordChange.checkReuse(hasher::matches, po, password)
        accounts.changePassword(po.loginId, hasher.hash(password))
        accounts.finishReset(po.loginId)
        sessions.endFor(po.loginId, Sessions.EndReason.PASSWORD_RESET)
        jdbc.sql("DELETE FROM bo_registration_code").update()
        ctx.account = accounts.find(po.loginId)!!.snapshot()
        return mapOf("message" to "비밀번호를 다시 정했습니다. 새 비밀번호로 로그인하세요.")
    }

    private fun checkCode(
        code: String,
        ctx: RequestContext,
    ) {
        val row =
            jdbc
                .sql("SELECT code_hash, expires_at > ${DbTime.NOW}, failures FROM bo_registration_code WHERE id = 1")
                .query { rs, _ -> Triple(rs.getBytes(1), rs.getInt(2) == 1, rs.getInt(3)) }
                .optional()
                .orElse(null)
        if (row == null || !row.second || row.third >= MAX_FAILURES) throw exhausted()
        if (!Digests.equal(row.first, Digests.sha384(code.toByteArray()))) {
            // 틀린 횟수는 이 트랜잭션 안에서 올린다 — 동시 요청으로 5회 제한을 넘지 못하게 (docs/05. 계정 그룹.md §2-8)
            ctx.commitFailure = true
            jdbc.sql("UPDATE bo_registration_code SET failures = failures + 1 WHERE id = 1").update()
            val left = MAX_FAILURES - row.third - 1
            throw if (left <= 0) exhausted() else ApiException(400, "CODE_MISMATCH", "임시번호가 맞지 않습니다. (남은 횟수 ${left}회)", "INVALID")
        }
    }

    private fun checkPassword(secret: Map<String, String>): String {
        val password = secret["password"].orEmpty()
        if (password != secret["confirm"]) throw ApiException.invalid("비밀번호 확인이 일치하지 않습니다.")
        PasswordRule.violations(password).firstOrNull()?.let { throw ApiException.invalid("비밀번호 규칙: $it") }
        return password
    }

    private fun exhausted() = ApiException(400, "CODE_EXHAUSTED", "임시번호를 더 쓸 수 없습니다. 서버를 다시 시작해 새 번호를 받으세요.", "INVALID")

    companion object {
        private const val CODE_SECONDS = 600L
        private const val MAX_FAILURES = 5
    }
}
