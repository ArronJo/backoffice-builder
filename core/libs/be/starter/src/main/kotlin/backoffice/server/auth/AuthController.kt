package backoffice.server.auth

import backoffice.crypto.Randoms
import backoffice.crypto.password.PasswordHasher
import backoffice.pii.PiiType
import backoffice.server.account.Account
import backoffice.server.account.AccountLocks
import backoffice.server.account.Accounts
import backoffice.server.account.DeviceInfo
import backoffice.server.account.LoginTrace
import backoffice.server.audit.AuditWriter
import backoffice.server.db.DbTime
import backoffice.server.pii.PiiCrypto
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 로그인 · 로그아웃 · 세션 상태 — docs/03. 로그인.md.
 * 판정 순서: ID 가 backoffice 에 있으면 비밀번호만 본다 → 없을 때만 AD (§2-1 ~ §2-3).
 * 실패 문구는 하나, 잠김 문구는 하나 — 어떤 ID 가 있는지 문구로 알아내지 못하게 (§2-7 · §2-8 · §2-9).
 */
@RestController
class AuthController(
    private val blocks: backoffice.server.notice.Blocks,
    private val jdbc: JdbcClient,
    private val envelopes: Envelopes,
    private val accounts: Accounts,
    private val hasher: PasswordHasher,
    private val hashes: HashAhead,
    private val sessions: Sessions,
    private val device: DeviceInfo,
    private val writer: AuditWriter,
    private val policy: backoffice.server.account.AccountPolicy,
    private val ad: ObjectProvider<AdDirectory>,
) {
    private val log = LoggerFactory.getLogger(AuthController::class.java)

    @EventListener(ApplicationReadyEvent::class)
    fun announce() {
        if (ad.ifAvailable == null) log.info("AD 연동: 없음 — AD 로그인은 늘 실패한다")
        pepperCensus()
    }

    /**
     * 페퍼 kid 별 계정 수를 한 줄 — 페퍼를 바꾼 뒤 계정이 새 페퍼로 옮겨 갔는지 본다.
     * 설정에 없는 kid 의 계정은 로그인할 수 없다 — 관리자가 비밀번호를 초기화해야 한다 (docs/10. 암호화/04. 비밀번호 해시.md §4-3-1 · §4-3-2)
     */
    fun pepperCensus(): String {
        val counts = accounts.countByPepperKid()
        val known = hasher.kids().toSet()
        val missing = counts.keys - known
        val parts =
            counts.map { (kid, n) -> if (kid in known) "kid $kid: $n" else "kid $kid: $n [설정에 없음 — 로그인 불가, 비밀번호 초기화 필요]" }
        val line = "비밀번호 페퍼 kid 별 계정 수 — ${parts.ifEmpty { listOf("계정 없음") }.joinToString(" · ")} (active-kid ${hasher.activeKid})"
        if (missing.isEmpty()) log.info(line) else log.warn(line)
        return line
    }

    data class LoginRequest(
        val loginId: String = "",
        val sealed: Sealed? = null,
    )

    data class LoginResult(
        val loginId: String,
        val role: String,
        val mustChangePassword: Boolean,
    )

    @BackofficeApi(public = true)
    @PostMapping("/api/auth/nonce")
    fun nonce(): Envelopes.Nonce = envelopes.issue()

    @BackofficeApi(public = true, action = "LOGIN")
    @PostMapping("/api/auth/login")
    fun login(
        @RequestBody body: LoginRequest,
        req: HttpServletRequest,
    ): LoginResult {
        val ctx = RequestContext.of(req)
        // "누가" 는 접속 IP — 로그인을 마치기 전에는 누가 입력했는지 모른다. 이미 다른 계정으로 로그인된 브라우저여도 그 계정이 아니다.
        // 입력한 ID 는 request.loginId 에 남는다 (docs/09. 감사 로그/02. 레코드.md §1-2-1)
        ctx.actor = ctx.clientIp
        // ID 형식이 아닌 값(ID 칸에 비밀번호를 친 실수 등)은 감사 기록에 남기지 않는다 (레코드 §1-2-2)
        val id = PasswordRule.normalizeId(body.loginId)
        // 기록에는 다듬은 ID(앞뒤 빈칸 없음 · 소문자)를 남긴다 — 친 그대로 남기면 빈칸을 붙인 로그인이 로그인 기기 목록에서 빠진다 (docs/05. 계정 그룹.md §4-3)
        ctx.requestBody = body.copy(loginId = if (PasswordRule.idViolation(body.loginId) != null) NOT_AN_ID else id)
        if (id.isEmpty()) throw failed()
        val password = envelopes.open(body.sealed, "/api/auth/login")["password"] ?: throw failed()
        // ASCII 밖 글자는 ID 로 받지 않는다 — 소문자로 바꾸면 ASCII 가 되는 글자(켈빈 기호 U+212A → k)로 기록에는 'ID 형식 아님' 을 남기고
        // 실제 계정에 비밀번호를 대입할 수 있다. 응답 시간은 계정이 없을 때와 같게 해시 확인을 한 번 한다
        if (body.loginId.any { it.code > ASCII_MAX }) {
            hashes.matches(password, hashes.dummyHash)
            throw failed()
        }
        val account = accounts.find(id)
        if (account == null) {
            hashes.matches(password, hashes.dummyHash)
            return adLogin(id, password, ctx, req)
        }
        // 잠긴 계정 · 장기 미사용 계정은 비밀번호가 틀려도 잠김을 알린다 (docs/03. 로그인.md §2-8 — 그 ID 가 있다는 것이 드러나는 것은 받아들인다).
        // 다만 응답 시간은 같게 한다 — 판정 전에 해시 확인을 늘 한 번 한다 (§2-7-1)
        val verdict = hashes.verify(password, account.passwordHash)
        refuseLocked(account, ctx)
        if (verdict != PasswordHasher.Verdict.MATCH) {
            // 페퍼가 설정에 없는 계정도 비밀번호 틀림과 같은 응답 · 같은 횟수 증가 — 계정이 있는지 · 어떤 상태인지 응답으로 알아내지 못하게.
            // 이유는 서버 로그에만 남긴다. 같은 시각 감사 로그의 LOGIN_FAILED 기록이 그 계정이다 (docs/10. 암호화/04. 비밀번호 해시.md §4-3-2)
            if (verdict == PasswordHasher.Verdict.UNKNOWN_PEPPER) {
                log.warn("로그인 거절 — 저장값의 페퍼 kid {} 가 설정에 없다. 관리자가 비밀번호를 초기화해야 한다", PasswordHasher.pepperKid(account.passwordHash))
            }
            // 실패 횟수는 이 트랜잭션 안에서 올리고 실패 기록과 함께 남긴다 — 동시 요청이 옛 횟수를 읽지 못하게 (docs/04. 비밀번호.md §4-6)
            ctx.commitFailure = true
            val locked = accounts.recordFailure(id)
            if (locked) {
                sessions.endFor(id, Sessions.EndReason.LOCKED)
                AccountLocks.failed(writer, ctx, id, accounts.find(id)?.snapshot())
            }
            throw if (locked) locked() else failed()
        }
        // 임시 비밀번호는 발급부터 24시간만 — 지나면 거절하고 상태는 그대로 둔다 (docs/04. 비밀번호.md §5-7)
        if (account.status == Account.STATUS_ISSUED && account.tempPasswordExpired) throw failed()
        // BO 차단 — 비밀번호가 맞은 뒤에만 알린다. 먼저 거절하면 응답으로 어느 ID 가 owner 이상인지 드러난다 (docs/22. 공지사항.md §5)
        if (!(MinRole.OWNER.allows(account.role) && account.roleValid)) blocks.bo()?.let { throw blocks.boBlockedError(it) }
        // 비용 인자가 낮거나 활성 페퍼가 아니면 그 자리에서 활성 페퍼로 다시 해시한다 (docs/10. 암호화/04. 비밀번호 해시.md §4-3 · §4-5)
        if (hasher.needsRehash(account.passwordHash)) accounts.updateHash(id, hasher.hash(password))
        accounts.loginSucceeded(id, LoginTrace("", ctx.clientIp, device.userAgent(req), device.country(ctx.clientIp)))
        val (token, kicked) =
            sessions.create(id, "LOCAL", account.role, account.employeeNo, account.deptCode, null, null, ctx.clientIp)
        ctx.issuedSessionToken = token
        if (kicked) terminateRecord(id, ctx)
        // 성공한 로그인은 ID 를 늘 남긴다 — 인증을 마친 값이라 비밀번호를 잘못 친 것일 수 없다
        ctx.requestBody = body.copy(loginId = id)
        return LoginResult(id, account.role.name, policy.mustChangePassword(account))
    }

    /**
     * 잠긴 계정 · 장기 미사용 계정 — 비밀번호가 맞든 틀리든 잠김을 알린다 (docs/03. 로그인.md §2-8).
     * 장기 미사용은 배치가 돌기 전에 들어오는 것을 막는다. 응답은 일반 잠금과 같다(장기 미사용인지 드러내지 않는다).
     * 잠금과 감사 기록은 실패 기록과 같은 트랜잭션에 남긴다 (docs/06. 사용자 관리.md §2-1)
     */
    private fun refuseLocked(
        account: Account,
        ctx: RequestContext,
    ) {
        // primary-owner 초기화 대기 중에는 옛 비밀번호로 들어오지 못한다 — 초기화는 옛 비밀번호를 끝내려고 하는 것이다 (docs/05. 계정 그룹.md §3-2-1)
        if (account.lockedReason != null || account.resetPending) throw locked()
        if (!policy.dormant(account)) return
        val id = account.loginId
        ctx.commitFailure = true
        if (accounts.lock(id, Account.LOCK_DORMANT) == 1) {
            sessions.endFor(id, Sessions.EndReason.LOCKED)
            AccountLocks.dormantAtLogin(writer, ctx, account, policy.dormantLockDays, accounts.find(id)?.snapshot())
        }
        throw locked()
    }

    /** backoffice 에 없는 ID — AD 로 본다. 실패는 backoffice 도 세어 5회면 막는다 (§2-9 · §2-10) */
    private fun adLogin(
        id: String,
        password: String,
        ctx: RequestContext,
        req: HttpServletRequest,
    ): LoginResult {
        // ID 로 볼 수 있는 값(영문 소문자 · 숫자, 64자 이하)만 실패 표(bo_unknown_login)에 쌓는다 —
        // ID 칸에 친 비밀번호(규칙상 특수문자가 든다)가 평문으로 남지 않게, 임의 글자로 표를 불리지 못하게 (docs/03. 로그인.md §2-9)
        if (!UNKNOWN_ID.matches(id)) throw failed()
        val unknown =
            jdbc
                .sql("SELECT failed_count, blocked_at IS NOT NULL FROM bo_unknown_login WHERE login_id = ?")
                .param(id)
                .query { rs, _ -> rs.getInt(1) to (rs.getInt(2) == 1) }
                .optional()
                .orElse(0 to false)
        if (unknown.second) throw locked()
        // 트랜잭션 전에 물어 둔 답이다 — 여기서 물으면 AD 가 느릴 때 DB 쓰기 잠금을 쥔 채 기다린다 ([HashAhead])
        val user = hashes.adUser(id, password)
        if (user == null || listOf(user.employeeNo, user.name, user.deptCode, user.deptName).any(String::isBlank)) {
            // 실패 횟수는 이 트랜잭션 안에서 올린다 (위 로컬 계정과 같은 이유)
            ctx.commitFailure = true
            UnknownLogins.recordFailure(jdbc, id)
            if (unknown.first + 1 == Account.MAX_FAILURES) AccountLocks.failed(writer, ctx, id, null)
            throw if (unknown.first + 1 >= Account.MAX_FAILURES) locked() else failed()
        }
        blocks.bo()?.let { throw blocks.boBlockedError(it) }
        UnknownLogins.clear(jdbc, id)
        // AD 로그인의 등급은 사용자다. 계정 행을 만들지 않는다 (§2-4). 이름은 암호화해 세션 행에 둔다 (§2-6)
        val (token, kicked) =
            sessions.create(
                id,
                "AD",
                Role.USER,
                user.employeeNo,
                user.deptCode,
                user.deptName,
                PiiCrypto.encrypt(PiiType.NAME_KO, user.name),
                ctx.clientIp,
            )
        ctx.issuedSessionToken = token
        if (kicked) terminateRecord(id, ctx)
        ctx.requestBody = (ctx.requestBody as? LoginRequest)?.copy(loginId = id) ?: ctx.requestBody
        log.info("AD 로그인 — 기기 {}", device.parse(device.userAgent(req))?.browser)
        return LoginResult(id, Role.USER.name, false)
    }

    /** 새 로그인이 이전 세션을 끊은 기록 (docs/09. 감사 로그/02. 레코드.md §2-23) */
    private fun terminateRecord(
        id: String,
        ctx: RequestContext,
    ) {
        ctx.extraRecords +=
            writer.record("SESSION_TERMINATE", id, ctx.method, mapOf("reason" to "OTHER_LOGIN", "newIp" to ctx.clientIp), "SUCCESS", AuditWriter.Extra(client = ctx.client()))
    }

    /** 로그아웃 — 서버가 세션 행을 지우고 쿠키 · 브라우저 저장 값을 지운다 (§6-23 · §6-24) */
    @BackofficeApi(minRole = [MinRole.ANY], passwordChange = true)
    @PostMapping("/api/auth/logout")
    fun logout(req: HttpServletRequest): Map<String, Boolean> {
        val ctx = RequestContext.of(req)
        ctx.sessionInfo?.let { sessions.end(it.idHash, Sessions.EndReason.LOGOUT) }
        ctx.clearCookie = true
        return mapOf("ok" to true)
    }

    data class SessionStatus(
        val active: Boolean,
        val remaining: Long,
        val absoluteRemaining: Long,
        val ended: Ended?,
        /** 이 세션의 로그인 ID — 다른 탭에서 사람이 바뀐 것을 화면이 알아챈다 */
        val loginId: String? = null,
    ) {
        data class Ended(
            val reason: String,
            val message: String,
            val at: String?,
            val ip: String?,
        )
    }

    /** 세션 상태 확인 — 마지막 사용 시각을 갱신하지 않는다 (§6-8). 감사 로그는 세션마다 1시간에 한 줄 (§6-32) */
    @BackofficeApi(public = true, action = "SESSION_STATUS")
    @PostMapping("/api/session/status")
    fun status(req: HttpServletRequest): SessionStatus {
        val ctx = RequestContext.of(req)
        return when (val s = ctx.session) {
            is RequestContext.SessionState.Valid -> {
                val (rem, abs) = sessions.remaining(s.session.idHash) ?: (0L to 0L)
                SessionStatus(true, rem, abs, null, s.session.loginId)
            }

            is RequestContext.SessionState.Ended -> {
                SessionStatus(false, 0, 0, ended(s))
            }

            RequestContext.SessionState.None -> {
                SessionStatus(false, 0, 0, null)
            }
        }
    }

    /** 연장 — 그때부터 다시 30분, 최대 시간은 넘지 않는다 (§6-5 · §6-17). 요청 자체가 마지막 사용 시각을 갱신한다 */
    @BackofficeApi(minRole = [MinRole.ANY], passwordChange = true)
    @PostMapping("/api/session/extend")
    fun extend(req: HttpServletRequest): SessionStatus {
        val s = RequestContext.of(req).sessionInfo ?: throw ApiException.denied()
        val (rem, abs) = sessions.remaining(s.idHash) ?: (0L to 0L)
        return SessionStatus(true, rem, abs, null, s.loginId)
    }

    companion object {
        /** 로그인 실패는 이유와 상관없이 한 문구 (§2-7) */
        fun failed() = ApiException(401, "LOGIN_FAILED", "ID 또는 비밀번호가 맞지 않습니다.", "LOGIN_FAILED")

        /**
         * 없는 ID 의 실패 표에 적는 값 — 64자까지(AD 의 ID 는 backoffice 의 ID 규칙(20자)과 다를 수 있다), 영문 소문자 · 숫자만.
         * . _ - 도 비밀번호 규칙의 특수문자라, 그것만 쓴 비밀번호가 ID 칸에 잘못 들어가면 저장된다 (보안 스캔, 사용자 결정 2026-12-11)
         */
        internal val UNKNOWN_ID = Regex("^[a-z0-9]{1,64}$")
        private const val ASCII_MAX = 0x7F

        /** ID 형식이 아닌 입력을 감사 기록에 남길 때 쓰는 값 */
        const val NOT_AN_ID = "<ID 형식 아님>"

        /** 잠김 — 모든 계정 · 등급에 같은 문구 (§2-8) */
        fun locked() = ApiException(401, "ACCOUNT_LOCKED", "계정이 잠겼습니다.", "LOGIN_FAILED")

        /** 세션 종료 문구 (docs/03. 로그인.md §7) */
        val endMessages =
            mapOf(
                "OTHER_LOGIN" to "다른 곳에서 로그인되어 종료되었습니다.",
                "IDLE" to "30분 동안 사용하지 않아 종료되었습니다.",
                "ABSOLUTE" to "로그인한 지 6시간이 지나 종료되었습니다.",
                "LOCKED" to "계정이 잠겨 종료되었습니다.",
                "DELETED" to "계정이 삭제되어 종료되었습니다.",
                "ROLE_CHANGED" to "권한이 바뀌어 종료되었습니다. 다시 로그인하세요.",
                "PASSWORD_RESET" to "비밀번호가 초기화되어 종료되었습니다.",
                "AD_DISABLED" to "그룹웨어 계정이 사용 중지되어 종료되었습니다.",
                "ADMIN" to "관리자가 접속을 종료했습니다.",
            )

        fun ended(s: RequestContext.SessionState.Ended) = SessionStatus.Ended(s.reason, endMessages[s.reason] ?: "세션이 종료되었습니다.", s.newAt, s.newIp)
    }
}
