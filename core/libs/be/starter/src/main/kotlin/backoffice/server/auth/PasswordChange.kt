package backoffice.server.auth

import backoffice.crypto.password.PasswordHasher
import backoffice.server.account.Account
import backoffice.server.account.AccountLocks
import backoffice.server.account.Accounts
import backoffice.server.audit.AuditWriter
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 본인 비밀번호 변경 — 임시 비밀번호 · 90일 만료 · 본인 변경이 모두 이 API 다 (docs/16. 화면.md §4).
 * 현재 비밀번호를 틀리면 로그인과 같은 횟수에 더한다 (docs/04. 비밀번호.md §4-3). 바꾸면 세션 번호를 새로 준다 (docs/03. 로그인.md §6-27).
 */
@RestController
class PasswordChange(
    private val accounts: Accounts,
    private val hashes: HashAhead,
    private val envelopes: Envelopes,
    private val sessions: Sessions,
    private val writer: AuditWriter,
) {
    data class ChangeRequest(
        val sealed: Sealed? = null,
    )

    @BackofficeApi(minRole = [MinRole.ANY], action = "PASSWORD_CHANGE", passwordChange = true)
    @PostMapping("/api/password/change")
    fun change(
        @RequestBody body: ChangeRequest,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val s = ctx.sessionInfo ?: throw ApiException.denied()
        if (s.isAd) throw ApiException.denied("그룹웨어 계정의 비밀번호는 그룹웨어에서 바꿉니다.")
        val account = accounts.find(s.loginId) ?: throw ApiException.denied()
        val secret = envelopes.open(body.sealed, "/api/password/change")
        val verdict = hashes.verify(secret["current"].orEmpty(), account.passwordHash)
        if (verdict == PasswordHasher.Verdict.UNKNOWN_PEPPER) throw pepperMissing()
        if (verdict != PasswordHasher.Verdict.MATCH) {
            // 실패 횟수는 이 트랜잭션 안에서 올리고 실패 기록과 함께 남긴다 — 동시 요청이 옛 횟수를 읽지 못하게 (docs/04. 비밀번호.md §4-6)
            ctx.commitFailure = true
            val locked = accounts.recordFailure(s.loginId)
            if (locked) {
                sessions.endFor(s.loginId, Sessions.EndReason.LOCKED)
                AccountLocks.failed(writer, ctx, s.loginId, accounts.find(s.loginId)?.snapshot())
            }
            throw if (locked) AuthController.locked() else ApiException(400, "PASSWORD_MISMATCH", "현재 비밀번호가 맞지 않습니다.", "INVALID")
        }
        val next = secret["next"].orEmpty()
        if (next != secret["confirm"]) throw ApiException.invalid("새 비밀번호 확인이 일치하지 않습니다.")
        PasswordRule.violations(next).firstOrNull()?.let { throw ApiException.invalid("비밀번호 규칙: $it") }
        checkReuse(hashes::matches, account, next)
        accounts.changePassword(s.loginId, hashes.hash(next))
        ctx.issuedSessionToken = sessions.rotate(s.idHash)
        ctx.account = accounts.find(s.loginId)!!.snapshot()
        return mapOf("message" to "비밀번호를 바꿨습니다.")
    }

    companion object {
        /**
         * 저장값의 페퍼가 설정에 없어 비밀번호를 확인할 수 없다 — 로그인한 뒤라 계정이 있는 것은 이미 알려져 있다.
         * 실패 횟수에 더하지 않는다 (docs/10. 암호화/04. 비밀번호 해시.md §4-3-2)
         */
        fun pepperMissing() = ApiException(400, "PASSWORD_RESET_REQUIRED", "비밀번호를 확인할 수 없습니다. 관리자에게 비밀번호 초기화를 요청하세요.", "INVALID")

        /**
         * 재사용 금지 — 지금 비밀번호 · 직전 · 그 전 (docs/04. 비밀번호.md §2). 지금 값(임시 비밀번호일 수 있다)까지 함께 본다.
         * 예전 페퍼로 만든 이력도 그 페퍼가 설정에 있으면 확인된다. 설정에서 뺀 페퍼의 이력은 확인할 수 없어 걸리지 않는다 (10. 암호화/04 §4-3-2).
         */
        fun checkReuse(
            matches: (String, String) -> Boolean,
            account: Account,
            next: String,
        ) {
            val used = listOfNotNull(account.passwordHash, account.previousHash1, account.previousHash2)
            if (used.any { matches(next, it) }) throw ApiException.invalid("최근에 쓴 비밀번호는 다시 쓸 수 없습니다.")
        }
    }
}
