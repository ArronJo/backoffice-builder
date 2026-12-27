package backoffice.server.auth

import backoffice.crypto.Randoms
import backoffice.crypto.password.PasswordHasher
import backoffice.server.account.Accounts
import backoffice.server.web.ApiException
import backoffice.server.web.BeforeTx
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import org.springframework.beans.factory.ObjectProvider
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 비밀번호 해시(Argon2id)를 트랜잭션 전에 계산해 두고, 처리기는 그 결과를 꺼내 쓴다 (docs/04. 비밀번호.md §4-6-1).
 * 판정 · 실패 횟수 · 잠금은 전과 같이 트랜잭션 안에서 한다 — 여기서는 "이 비밀번호와 이 저장값이 맞는가" 만 구한다.
 * 저장값까지 열쇠로 삼으므로, 그 사이에 비밀번호가 바뀌면 미리 구한 답은 쓰이지 않는다.
 * 그룹웨어(AD)에 묻는 일도 같이 먼저 한다 — 잠금을 쥔 채 물으면 AD 가 느릴 때 다른 모든 요청이 실패한다 (소스 검수, 2026-12-27).
 *
 * 계산하는 양은 비밀번호가 맞든 틀리든 같아야 한다 — 다르면 응답 시간으로 맞았는지 알 수 있고, 실패 횟수에 세지 않는 길로 대입할 수 있다.
 * 비밀번호를 확인하는 API([CONFIRM_PATHS] · [CHANGE_PATH])에서만 계산한다 (소스 검수, 2026-12-27)
 */
@Component
class HashAhead(
    private val hasher: PasswordHasher,
    private val accounts: Accounts,
    private val envelopes: Envelopes,
    private val mapper: JsonMapper,
    private val jdbc: JdbcClient,
    private val ad: ObjectProvider<AdDirectory>,
) : BeforeTx {
    /** 없는 ID 에도 비밀번호 검증 한 번만큼 시간을 쓴다 — 응답 시간으로 ID 가 있는지 알아내지 못하게 (docs/03. 로그인.md §2-7-1) */
    val dummyHash: String by lazy { hasher.hash(Randoms.tempPassword()) }

    /** 트랜잭션 안에서 계산한 횟수 — 0 이어야 한다(시험이 본다) */
    val insideTx = AtomicLong()

    // 로그인 전 요청이 계산 자리를 다 차지해도 로그인한 사람의 비밀번호 확인은 되게 자리를 나눈다
    private val publicSlots = Semaphore(SLOTS, true)
    private val sessionSlots = Semaphore(SLOTS, true)

    // AD 를 기다리는 요청이 위 자리를 쥐고 있으면 backoffice 계정까지 로그인하지 못한다 — 따로 둔다
    private val publicAdSlots = Semaphore(SLOTS, true)
    private val sessionAdSlots = Semaphore(SLOTS, true)

    /** 요청 하나가 미리 계산한 것 */
    class Done {
        val verdicts = HashMap<Pair<String, String>, PasswordHasher.Verdict>()
        var next: Pair<String, String>? = null

        /** AD 에 물은 (ID, 비밀번호)와 그 답 */
        var ad: Pair<Pair<String, String>, AdDirectory.AdUser?>? = null
    }

    override fun before(
        ctx: RequestContext,
        admitted: Boolean,
    ) {
        val login = ctx.path in LOGIN_PATHS
        if (!login && !(admitted && (ctx.path == CHANGE_PATH || ctx.path in CONFIRM_PATHS))) return
        // 처리기와 같은 해석기로 읽는다 — 읽히지 않으면 처리기가 거절한다
        val body = runCatching { mapper.readValue(ctx.rawBody, Body::class.java) }.getOrNull()
        val secret = body?.sealed?.let { envelopes.peek(it, ctx.path) } ?: return
        val done = Done()
        if (login) {
            val password = secret["password"].orEmpty()
            val stored = accountHash(body.loginId.orEmpty())
            slot(publicSlots) { done.verdict(password, stored ?: dummyHash) }
            if (stored == null && ctx.path == LOGIN_PATH) adLogin(done, body.loginId.orEmpty(), password)
        } else {
            session(ctx, secret, done)
        }
        ctx.hashes = done
    }

    /** 로그인한 사람의 비밀번호 확인 · 변경 — 처리기가 꺼내 쓰는 칸만 읽는다 */
    private fun session(
        ctx: RequestContext,
        secret: Map<String, String>,
        done: Done,
    ) {
        val s = ctx.sessionInfo ?: return
        val change = ctx.path == CHANGE_PATH
        val current = secret[if (change) "current" else "password"].orEmpty()
        if (s.isAd) {
            if (!change) askAd(done, sessionAdSlots, s.loginId, current)
            return
        }
        val account = accounts.find(s.loginId) ?: return
        slot(sessionSlots) {
            done.verdict(current, account.passwordHash)
            val next = secret["next"]
            // 새 비밀번호의 이력 비교 · 해시는 지금 비밀번호가 틀려도 똑같이 한다 — 맞을 때만 하면 응답 시간이 몇 배로 달라진다
            if (change && next != null && PasswordRule.violations(next).isEmpty()) {
                listOfNotNull(account.passwordHash, account.previousHash1, account.previousHash2).forEach { done.verdict(next, it) }
                done.next = next to hasher.hash(next)
            }
        }
    }

    /** backoffice 에 없는 ID 의 로그인 — 로그인 처리기가 AD 에 물을 요청만 먼저 묻는다. 이미 막힌 ID 는 묻지 않는다 */
    private fun adLogin(
        done: Done,
        loginId: String,
        password: String,
    ) {
        val id = PasswordRule.normalizeId(loginId)
        if (loginId.any { it.code > ASCII_MAX } || !AuthController.UNKNOWN_ID.matches(id)) return
        val blocked =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_unknown_login WHERE login_id = ? AND blocked_at IS NOT NULL")
                .param(id)
                .query(Int::class.java)
                .single() > 0
        if (!blocked) askAd(done, publicAdSlots, id, password)
    }

    private fun askAd(
        done: Done,
        slots: Semaphore,
        id: String,
        password: String,
    ) {
        val directory = ad.ifAvailable ?: return
        slot(slots) { done.ad = (id to password) to ask(directory, id, password) }
    }

    /** AD 오류는 비밀번호가 틀린 것과 같게 본다. 빈 비밀번호는 묻지 않는다 — LDAP 은 이름만 있는 접속을 성공으로 답하기도 한다 (RFC 4513 §5.1.2) */
    private fun ask(
        directory: AdDirectory,
        id: String,
        password: String,
    ): AdDirectory.AdUser? = if (password.isEmpty()) null else runCatching { directory.authenticate(id, password) }.getOrNull()

    /** AD 의 답 — 미리 물은 것을 꺼낸다. 연동이 없거나 비밀번호가 틀리면 null */
    fun adUser(
        id: String,
        password: String,
    ): AdDirectory.AdUser? {
        val directory = ad.ifAvailable ?: return null
        val ctx = current()
        ctx
            ?.hashes
            ?.ad
            ?.takeIf { it.first == id to password }
            ?.let { return it.second }
        if (ctx != null && ctx.path in LOGIN_PATHS) throw busy()
        insideTx.incrementAndGet()
        return ask(directory, id, password)
    }

    fun verify(
        password: String,
        stored: String,
    ): PasswordHasher.Verdict {
        val ctx = current()
        ctx
            ?.hashes
            ?.verdicts
            ?.get(password to stored)
            ?.let { return it }
        // 그 사이 저장값이 바뀌었다 — 로그인 전 요청은 잠금을 쥔 채 계산하지 않고 다시 보내게 한다
        if (ctx != null && ctx.path in LOGIN_PATHS) throw busy()
        insideTx.incrementAndGet()
        return hasher.verify(password, stored)
    }

    fun matches(
        password: String,
        stored: String,
    ): Boolean = verify(password, stored) == PasswordHasher.Verdict.MATCH

    fun hash(password: String): String {
        current()
            ?.hashes
            ?.next
            ?.takeIf { it.first == password }
            ?.let { return it.second }
        insideTx.incrementAndGet()
        return hasher.hash(password)
    }

    private fun Done.verdict(
        password: String,
        stored: String,
    ) {
        verdicts.getOrPut(password to stored) { hasher.verify(password, stored) }
    }

    /** 로그인 처리기와 같은 기준 — 빈 ID · ASCII 밖 글자가 든 ID 는 계정으로 보지 않는다 */
    private fun accountHash(loginId: String): String? {
        val id = PasswordRule.normalizeId(loginId)
        return if (id.isEmpty() || loginId.any { it.code > ASCII_MAX }) null else accounts.find(id)?.passwordHash
    }

    private fun slot(
        slots: Semaphore,
        work: () -> Unit,
    ) {
        if (!slots.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS)) throw busy()
        try {
            work()
        } finally {
            slots.release()
        }
    }

    private fun busy() = ApiException(503, "BUSY", "요청이 많습니다. 잠시 뒤 다시 시도하세요.", "INVALID")

    private fun current(): RequestContext? = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request?.let(RequestContext::current)

    /** 미리 볼 칸만 — 나머지 칸은 처리기가 본다 */
    private data class Body(
        val loginId: String? = null,
        val sealed: Sealed? = null,
    )

    companion object {
        private const val LOGIN_PATH = "/api/auth/login"

        /** 로그인하지 않고 비밀번호를 확인하는 API */
        val LOGIN_PATHS = setOf(LOGIN_PATH, "/api/auth/unlock-request")

        /** 본인 비밀번호 변경 — 봉투의 `current` · `next` */
        const val CHANGE_PATH = "/api/password/change"

        /** 본인 비밀번호를 다시 확인하는 API([PasswordConfirm]) — 봉투의 `password`. 봉투를 받는 API 를 더하면 여기에도 더한다(시험이 본다) */
        val CONFIRM_PATHS =
            setOf(
                "/api/pii/auth",
                "/api/pii-access/request",
                "/api/pii-access/approve",
                "/api/pii-access/reject",
                "/api/signup/requests/approve",
                "/api/signup/requests/reject",
                "/api/attachments/delete",
            )
        private const val ASCII_MAX = 127
        private const val WAIT_SECONDS = 5L

        /** 동시에 계산하는 수 — 하나가 메모리 19MiB 와 CPU 하나를 쓴다 */
        private val SLOTS = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 8)
    }
}
