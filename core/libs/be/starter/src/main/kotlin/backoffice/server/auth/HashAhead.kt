package backoffice.server.auth

import backoffice.crypto.Randoms
import backoffice.crypto.password.PasswordHasher
import backoffice.server.account.Accounts
import backoffice.server.web.ApiException
import backoffice.server.web.BeforeTx
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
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
 */
@Component
class HashAhead(
    private val hasher: PasswordHasher,
    private val accounts: Accounts,
    private val envelopes: Envelopes,
    private val mapper: JsonMapper,
) : BeforeTx {
    /** 없는 ID 에도 비밀번호 검증 한 번만큼 시간을 쓴다 — 응답 시간으로 ID 가 있는지 알아내지 못하게 (docs/03. 로그인.md §2-7-1) */
    val dummyHash: String by lazy { hasher.hash(Randoms.tempPassword()) }

    /** 트랜잭션 안에서 계산한 횟수 — 0 이어야 한다(시험이 본다) */
    val insideTx = AtomicLong()

    // 로그인 전 요청이 계산 자리를 다 차지해도 로그인한 사람의 비밀번호 확인은 되게 자리를 나눈다
    private val publicSlots = Semaphore(SLOTS, true)
    private val sessionSlots = Semaphore(SLOTS, true)

    /** 요청 하나가 미리 계산한 것 */
    class Done {
        val verdicts = HashMap<Pair<String, String>, PasswordHasher.Verdict>()
        var next: Pair<String, String>? = null
    }

    override fun before(
        ctx: RequestContext,
        admitted: Boolean,
    ) {
        val login = ctx.path in LOGIN_PATHS
        if (!login && !admitted) return
        // 처리기와 같은 해석기로 읽는다 — 읽히지 않으면 처리기가 거절한다
        val body = runCatching { mapper.readValue(ctx.rawBody, Body::class.java) }.getOrNull()
        val secret = body?.sealed?.let { envelopes.peek(it, ctx.path) } ?: return
        val done = Done()
        if (login) {
            val stored = accountHash(body.loginId.orEmpty()) ?: dummyHash
            slot(publicSlots) { done.verdict(secret["password"].orEmpty(), stored) }
        } else {
            val account = ctx.sessionInfo?.takeIf { !it.isAd }?.let { accounts.find(it.loginId) }
            val current = secret["current"] ?: secret["password"]
            if (account == null || current == null) return
            slot(sessionSlots) {
                done.verdict(current, account.passwordHash)
                val next = secret["next"]
                // 새 비밀번호 — 지금 것이 맞고 규칙을 지킬 때만 이력과 비교하고 해시한다
                if (next != null && done.verdicts.values.single() == PasswordHasher.Verdict.MATCH && PasswordRule.violations(next).isEmpty()) {
                    listOfNotNull(account.passwordHash, account.previousHash1, account.previousHash2).forEach { done.verdict(next, it) }
                    done.next = next to hasher.hash(next)
                }
            }
        }
        ctx.hashes = done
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

    private companion object {
        /** 로그인하지 않고 비밀번호를 확인하는 API */
        val LOGIN_PATHS = setOf("/api/auth/login", "/api/auth/unlock-request")
        const val ASCII_MAX = 127
        const val WAIT_SECONDS = 5L

        /** 동시에 계산하는 수 — 하나가 메모리 19MiB 와 CPU 하나를 쓴다 */
        val SLOTS = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 8)
    }
}
