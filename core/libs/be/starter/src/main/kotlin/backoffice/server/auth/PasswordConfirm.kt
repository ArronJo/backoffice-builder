package backoffice.server.auth

import backoffice.crypto.password.PasswordHasher
import backoffice.server.account.AccountLocks
import backoffice.server.account.Accounts
import backoffice.server.audit.AuditWriter
import backoffice.server.web.ApiException
import backoffice.server.web.RequestContext
import org.springframework.beans.factory.ObjectProvider
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/**
 * 본인 비밀번호 다시 확인 — 결재 승인 · 반려 · 원문 보기 · 권한 요청처럼 본인 확인이 필요한 동작이 함께 쓴다
 * (docs/07. 개인정보 처리.md §4-12-1). AD 계정은 AD 에 묻는다.
 * 틀리면 400 PASSWORD_MISMATCH, 틀린 횟수는 로그인과 합산하고 5회면 잠근다 (docs/04. 비밀번호.md §4-9)
 */
@Component
class PasswordConfirm(
    private val accounts: Accounts,
    private val hasher: PasswordHasher,
    private val sessions: Sessions,
    private val ad: ObjectProvider<AdDirectory>,
    private val writer: AuditWriter,
    private val jdbc: JdbcClient,
) {
    fun check(
        ctx: RequestContext,
        password: String,
    ) {
        val s = ctx.sessionInfo!!
        val ok =
            if (s.isAd) {
                adCheck(ctx, s.loginId, password)
            } else {
                val a = accounts.find(s.loginId) ?: throw ApiException.denied()
                val verdict = hasher.verify(password, a.passwordHash)
                if (verdict == PasswordHasher.Verdict.UNKNOWN_PEPPER) throw PasswordChange.pepperMissing()
                if (verdict != PasswordHasher.Verdict.MATCH) {
                    // 실패 횟수는 이 트랜잭션 안에서 올리고 실패 기록과 함께 남긴다 — 동시 요청이 옛 횟수를 읽지 못하게 (docs/04. 비밀번호.md §4-6)
                    ctx.commitFailure = true
                    val locked = accounts.recordFailure(s.loginId)
                    if (locked) {
                        sessions.endFor(s.loginId, Sessions.EndReason.LOCKED)
                        AccountLocks.failed(writer, ctx, s.loginId, accounts.find(s.loginId)?.snapshot())
                        throw AuthController.locked()
                    }
                    false
                } else {
                    accounts.resetFailures(s.loginId)
                    true
                }
            }
        if (!ok) throw ApiException(400, "PASSWORD_MISMATCH", "비밀번호가 맞지 않습니다.", "INVALID")
    }

    /**
     * AD 세션 — 틀린 횟수를 로그인의 없는 ID 실패와 합산하고 5회면 그 ID 를 막고 세션을 끝낸다 (docs/03. 로그인.md §2-9 ·
     * 모의해킹 6차 판단, 사용자 결정 2026-12-10). 세지 않으면 자리를 비운 화면에서 AD 비밀번호를 끝없이 대입할 수 있다
     */
    private fun adCheck(
        ctx: RequestContext,
        id: String,
        password: String,
    ): Boolean {
        val ok = ad.ifAvailable?.let { runCatching { it.authenticate(id, password) }.getOrNull() } != null
        if (ok) {
            UnknownLogins.clear(jdbc, id)
            return true
        }
        ctx.commitFailure = true
        val failures = UnknownLogins.recordFailure(jdbc, id)
        if (failures >= backoffice.server.account.Account.MAX_FAILURES) {
            sessions.endFor(id, Sessions.EndReason.LOCKED)
            if (failures == backoffice.server.account.Account.MAX_FAILURES) AccountLocks.failed(writer, ctx, id, null)
            throw AuthController.locked()
        }
        return false
    }
}
