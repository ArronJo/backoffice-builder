package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.audit.ChainChecks
import backoffice.server.audit.ChainWorker
import backoffice.server.auth.AdDirectory
import backoffice.server.auth.HashAhead
import backoffice.server.auth.Role
import backoffice.server.cli.UnlockPrimaryOwner
import backoffice.server.web.ApiCatalog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.web.bind.annotation.RequestBody
import java.nio.file.Files
import java.nio.file.Path

/**
 * 소스 검수(2026-12-27)에서 찾은 것 — 각 공격 · 고장을 "안전한 동작" 으로 단언한다.
 * 차단 IP 의 본문을 읽지 않는 것은 접속 IP 를 바꿔야 해서 공통 라이브러리의 IpBlockTest 에 있다
 */
@Suppress("MagicNumber")
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(SourceReviewTest.TestAd::class)
class SourceReviewTest {
    /** `slow` 로 시작하는 ID 는 답이 늦는 AD — 비밀번호는 [AD_PW] 하나 */
    @TestConfiguration
    class TestAd {
        @Bean
        fun directory() =
            object : AdDirectory {
                override fun authenticate(
                    loginId: String,
                    password: String,
                ): AdDirectory.AdUser? {
                    if (loginId.startsWith("slow")) Thread.sleep(AD_DELAY)
                    return if (password == AD_PW) AdDirectory.AdUser("AD-$loginId", "홍길동", "D1", "부서") else null
                }

                override fun isDisabled(loginId: String) = false
            }
    }

    companion object {
        private lateinit var db: Path

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            db = Files.createTempDirectory("source-review").resolve("t.db")
            TestKeys.register(r, db)
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
        }

        const val PW = "Test!2026aa"
        const val AD_PW = "Group!2026aa"

        /** DB 가 잠금을 기다리는 시간(5초)보다 길다 */
        const val AD_DELAY = 7_000L
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var hashes: HashAhead

    @Autowired lateinit var checks: ChainChecks

    @Autowired lateinit var worker: ChainWorker

    @Autowired lateinit var catalog: ApiCatalog

    @Test
    fun `세션 상태 — 지금 로그인한 ID 를 알려, 다른 탭의 화면이 사람이 바뀐 것을 알아챈다`() {
        val b = who("tabfirst", Role.USER)
        assertEquals("tabfirst", b.post("/api/session/status").body["loginId"].asString())
        // 같은 브라우저에서 로그아웃하고 다른 사람이 로그인 — 쿠키는 탭이 함께 쓴다
        assertEquals(200, b.post("/api/auth/logout").status)
        assertFalse("tabfirst" in b.post("/api/session/status").body.toString())
        who("tabsecond", Role.USER)
        assertEquals(200, b.login("tabsecond", PW).status)
        assertEquals("tabsecond", b.post("/api/session/status").body["loginId"].asString())
    }

    private fun who(
        id: String,
        role: Role,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    /** 봉투를 만드는 시간은 빼고 잰 응답 시간의 가운데 값(ms) */
    private fun median(
        times: Int,
        send: () -> (() -> Unit),
    ): Double =
        (1..times)
            .map {
                val call = send()
                Thread.sleep(120)
                val from = System.nanoTime()
                call()
                (System.nanoTime() - from) / 1e6
            }.sorted()[times / 2]

    @Test
    fun `비밀번호를 쓰지 않는 API 에 봉투를 실어도 맞았는지 응답 시간으로 알 수 없다`() {
        val b = who("review01", Role.USER)
        val path = "/api/session/extend"

        fun time(password: String) =
            median(9) {
                val sealed = b.seal(path, mapOf("current" to password, "password" to password, "next" to "Brand!New2027"))
                return@median { assertEquals(200, b.post(path, mapOf("sealed" to sealed)).status) }
            }
        time("Warm!2026aa")
        val wrong = time("Wrong!2026aa")
        val right = time(PW)
        println("[측정] 세션 연장 — 틀림 ${wrong}ms · 맞음 ${right}ms")
        assertTrue(right < wrong + 20, "틀림 ${wrong}ms · 맞음 ${right}ms")
    }

    @Test
    fun `비밀번호 변경은 지금 비밀번호가 틀려도 맞을 때와 같은 양을 계산한다`() {
        val b = who("review02", Role.USER)
        val path = "/api/password/change"
        val next = "Second!2026aa"

        fun send(
            current: String,
            to: String,
        ) = b.seal(path, mapOf("current" to current, "next" to to, "confirm" to to)).let { s -> { b.post(path, mapOf("sealed" to s)) } }
        assertEquals(200, send(PW, next)().status)

        // 새 비밀번호를 직전 비밀번호로 두면 맞아도 바뀌지 않는다 — 여러 번 잴 수 있다
        fun time(
            current: String,
            code: String,
        ) = median(9) {
            jdbc.sql("UPDATE bo_account SET failed_count = 0 WHERE login_id = 'review02'").update()
            val call = send(current, PW)
            return@median { assertEquals(code, call().code()) }
        }
        time("Warm!2026aa", "PASSWORD_MISMATCH")
        val wrong = time("Wrong!2026aa", "PASSWORD_MISMATCH")
        val right = time(next, "INVALID")
        println("[측정] 비밀번호 변경 — 틀림 ${wrong}ms · 맞음 ${right}ms")
        assertTrue(right < wrong * 1.6 && wrong < right * 1.6, "틀림 ${wrong}ms · 맞음 ${right}ms")
    }

    @Test
    fun `봉투를 받는 API 는 모두 잠금 밖에서 비밀번호를 확인한다`() {
        val sealed =
            catalog
                .all()
                .filter { e ->
                    !e.api.public &&
                        e.handler.methodParameters.any { p ->
                            p.hasParameterAnnotation(RequestBody::class.java) && p.parameterType.declaredFields.any { it.name == "sealed" }
                        }
                }.map { it.path }
                .toSet()
        // 내려받기는 삭제와 같은 요청 칸을 쓸 뿐 비밀번호를 확인하지 않는다
        assertEquals(HashAhead.CONFIRM_PATHS + HashAhead.CHANGE_PATH, sealed - "/api/attachments/download")

        // 쓰지 않는 칸을 함께 넣어도 잠금 안에서 계산하게 만들 수 없다
        val owner = who("review03", Role.OWNER)
        val before = hashes.insideTx.get()
        val path = "/api/pii/auth"
        val r = owner.post(path, mapOf("api" to "/api/customer/list", "query" to "{}", "sealed" to owner.seal(path, mapOf("current" to "x", "password" to PW))))
        assertEquals(200, r.status, r.toString())
        assertEquals(before, hashes.insideTx.get())
    }

    @Test
    fun `그룹웨어(AD)가 느려도 다른 사람의 요청은 곧바로 끝난다`() {
        val owner = who("review04", Role.OWNER)
        val before = hashes.insideTx.get()
        val waiting = Thread { Browser(port).login("slowreview", AD_PW) }.also { it.start() }
        Thread.sleep(1_500)
        val from = System.nanoTime()
        val r = owner.post("/api/dashboard")
        val took = (System.nanoTime() - from) / 1_000_000
        assertEquals(200, r.status, r.toString())
        assertTrue(took < 3_000, "${took}ms")
        assertTrue(waiting.isAlive, "AD 가 답하기 전에 끝나야 뜻이 있는 시험이다")
        waiting.join()
        assertEquals(before, hashes.insideTx.get())
    }

    @Test
    fun `AD 로그인 · 본인 확인의 판정은 그대로다 — 5회 틀리면 막는다`() {
        val before = hashes.insideTx.get()
        val b = Browser(port)
        assertEquals(200, b.login("aduser01", AD_PW).status)
        val owner = who("review05", Role.OWNER)
        val approver = "review05"
        val path = "/api/pii-access/request"

        fun request(password: String) =
            b.post(path, mapOf("kind" to "PII_VIEW", "target" to "customer", "approver" to approver, "sealed" to b.seal(path, mapOf("password" to password))))
        assertEquals("PASSWORD_MISMATCH", request("Wrong!2026aa").code())
        assertEquals(200, request(AD_PW).status)
        assertEquals(200, owner.post("/api/dashboard").status)

        val codes = (1..5).map { Browser(port).login("aduser02", "Wrong!2026aa").code() }
        assertEquals(List(4) { "LOGIN_FAILED" } + "ACCOUNT_LOCKED", codes)
        assertEquals("ACCOUNT_LOCKED", Browser(port).login("aduser02", AD_PW).code())
        assertEquals(before, hashes.insideTx.get())
    }

    @Test
    fun `비상 도구 unlock 은 장기 미사용으로 잠긴 primary-owner 도 푼다`() {
        val id = "reviewpo"
        if (accounts.primaryOwner() == null) accounts.insert(id, hasher.hash(PW), Role.PRIMARY_OWNER, "E-$id", "직원", "PRIMARY-OWNER", "t", null)
        jdbc
            .sql("UPDATE bo_account SET created_at = '2026-01-01T00:00:00.000Z', login_at = NULL, idle_reset_at = NULL, locked_reason = 'DORMANT' WHERE login_id = ?")
            .param(id)
            .update()
        assertEquals("ACCOUNT_LOCKED", Browser(port).login(id, PW).code())
        UnlockPrimaryOwner.main(arrayOf(db.toString()))
        assertNull(accounts.find(id)!!.lockedReason)
        val po = Browser(port)
        assertEquals(200, po.login(id, PW).status)

        // IP 위치 DB 올리기를 하다 창을 닫아도 다시 올릴 수 있다. 버려진 업로드에는 더 이어 붙이지 못한다
        fun begin(size: String) = po.post("/api/ip-geo/load/begin", mapOf("name" to "dbip-country-lite-2026-12.csv", "size" to size))
        val first = begin("1000")
        assertEquals(200, first.status, first.toString())
        assertEquals(200, begin("1001").status)
        val old = po.upload("/api/ip-geo/load/chunk", mapOf("id" to first.body["id"].asString(), "index" to "0"), "part", ByteArray(10))
        assertEquals(404, old.status, old.toString())
    }

    @Test
    fun `감사 체인 검증 — 읽을 수 없게 고친 줄도 어긋난 줄로 잡는다`() {
        val b = who("review06", Role.USER)
        repeat(3) { b.post("/api/dashboard") }
        worker.tick()
        assertTrue(checks.verify().ok)
        val (seq, record) =
            jdbc.sql("SELECT seq, record FROM bo_audit_chain ORDER BY seq LIMIT 1 OFFSET 1").query { rs, _ -> rs.getLong(1) to rs.getString(2) }.single()
        try {
            jdbc.sql("UPDATE bo_audit_chain SET record = '{broken' WHERE seq = ?").param(seq).update()
            val r = checks.verify()
            assertEquals(false to seq, r.ok to r.firstBad)
        } finally {
            jdbc.sql("UPDATE bo_audit_chain SET record = ? WHERE seq = ?").params(record, seq).update()
        }
        assertTrue(checks.verify().ok)
    }
}
