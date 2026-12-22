package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.auth.HashAhead
import backoffice.server.auth.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 보안 점검(2026-12-22)에서 고친 것 — 직원 이름 · 거절한 업로드 기록 · 그림 여러 장 · 사번 글자 */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReviewFixTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, Files.createTempDirectory("review-fix").resolve("t.db"))
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
        }

        const val PW = "Test!2026aa"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var hashes: HashAhead

    private fun who(
        id: String,
        role: Role,
        name: String,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", name, "D1", "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun records(action: String) =
        jdbc
            .sql("SELECT record FROM bo_audit_outbox UNION ALL SELECT record FROM bo_audit_chain")
            .query { rs, _ -> rs.getString(1) }
            .list()
            .filter { action in it }

    @Test
    fun `사용자 관리 목록은 이름을 그대로 보이고, 검색에 넣은 이름은 감사 기록에 남지 않는다`() {
        val owner = who("owner201", Role.OWNER, "남궁길동")
        val r = owner.post("/api/users/list", mapOf("q" to "궁길"))
        assertEquals(200, r.status, r.toString())
        assertEquals(listOf("남궁길동"), r.body["items"].values().map { it["name"].asString() })
        val log = records("/api/users/list")
        assertTrue(log.isNotEmpty())
        assertTrue(log.none { "궁길" in it }, log.toString())
    }

    @Test
    fun `본문을 읽기 전에 거절한 업로드도 감사 기록에 남는다`() {
        val user = who("user2011", Role.USER, "직원")
        assertEquals(403, user.upload("/api/board/attachment/upload", "X", "a.txt", "x".toByteArray()).status)
        assertTrue(records("FILE_UPLOAD").any { "user2011" in it && "DENIED" in it }, records("FILE_UPLOAD").toString())
        assertEquals(401, Browser(port).upload("/api/board/attachment/upload", "X", "a.txt", "x".toByteArray()).status)
        assertTrue(records("FILE_UPLOAD").any { "user2011" !in it && "DENIED" in it })
    }

    @Test
    fun `그림이 많은 글을 열어도 IP 를 막지 않는다`() {
        val owner = who("owner202", Role.OWNER, "직원")
        (1..30).toList().parallelStream().forEach { owner.postRaw("/api/board/attachment/image", mapOf("number" to "X", "id" to "$it")) }
        assertEquals(200, owner.post("/api/users/list").status)
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM bo_ip_block").query(Int::class.java).single())
    }

    @Test
    fun `사번은 영문 · 숫자만 받는다 — 닮은 글자로 다른 사람인 척하지 못한다`() {
        val owner = who("owner203", Role.OWNER, "직원")
        for ((i, no) in listOf("\u041012345", "\u0661234", "A 123").withIndex()) {
            val r = owner.post("/api/users/create", mapOf("loginId" to "made000$i", "employeeNo" to no, "name" to "가나", "deptCode" to "D1", "role" to "USER"))
            assertEquals(400, r.status, r.toString())
        }
        assertEquals(200, owner.post("/api/users/create", mapOf("loginId" to "made0009", "employeeNo" to "A-12.3_4", "name" to "가나", "deptCode" to "D1", "role" to "USER")).status)
    }

    @Test
    fun `비밀번호 해시는 DB 쓰기 잠금을 잡기 전에 계산한다 — 로그인 · 잠금 해제 요청 · 비밀번호 확인 · 변경`() {
        val owner = who("owner204", Role.OWNER, "직원")
        who("user2041", Role.USER, "직원")
        val before = hashes.insideTx.get()

        fun login(
            id: String,
            pw: String,
            path: String = "/api/auth/login",
        ) = Browser(port).let { it.post(path, mapOf("loginId" to id, "sealed" to it.seal(path, mapOf("password" to pw)))) }

        assertEquals(200, login("user2041", PW).status)
        assertEquals(401, login("user2041", "Wrong!2026aa").status)
        assertEquals(401, login("nobody2041", PW).status)
        // 잠긴 계정 — 맞은 비밀번호만 해제 요청이 된다
        assertEquals(200, owner.post("/api/users/lock", mapOf("loginId" to "user2041")).status)
        assertEquals("ACCOUNT_LOCKED", login("user2041", PW).code())
        for (pw in listOf("Wrong!2026aa", PW)) assertEquals(200, login("user2041", pw, "/api/auth/unlock-request").status)
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM bo_unlock_request WHERE login_id = 'user2041'").query(Int::class.java).single())

        fun change(
            current: String,
            next: String,
        ) = "/api/password/change".let { owner.post(it, mapOf("sealed" to owner.seal(it, mapOf("current" to current, "next" to next, "confirm" to next)))) }

        assertEquals("PASSWORD_MISMATCH", change("Wrong!2026aa", "Next!2026bb").code())
        assertEquals(400, change(PW, PW).status)
        assertEquals(200, change(PW, "Next!2026bb").status)
        assertEquals(200, login("owner204", "Next!2026bb").status)
        assertEquals(before, hashes.insideTx.get(), "잠금을 쥔 채 해시를 계산했다")
    }

    @Test
    fun `로그인 실패가 몰려도 로그인한 사람의 요청은 곧바로 끝난다`() {
        val owner = who("owner205", Role.OWNER, "직원")
        val flood = Executors.newFixedThreadPool(24)
        try {
            // 봉투는 미리 만들어 둔다 — 몰리는 동안에는 서버의 해시 계산만 남게
            val ready =
                (1..24).map { i ->
                    val b = Browser(port)
                    b to mapOf("loginId" to "ghost$i", "sealed" to b.seal("/api/auth/login", mapOf("password" to PW)))
                }
            val sent = ready.map { (b, body) -> flood.submit<Int> { b.post("/api/auth/login", body).status } }
            val t0 = System.nanoTime()
            assertEquals(200, owner.post("/api/users/list").status)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(ms < 1500, "${ms}ms")
            assertTrue(sent.map { it.get() }.all { it == 401 || it == 503 || it == 429 || it == 403 }, sent.map { it.get() }.toString())
        } finally {
            flood.shutdownNow()
            jdbc.sql("DELETE FROM bo_ip_block").update()
        }
    }

    @Test
    fun `계정 넷이 받지 않고 버텨도 다른 사람은 차례를 기다려 내려받고, 기다리는 동안 쓰기는 막히지 않는다`() {
        val owner = who("owner206", Role.OWNER, "직원")
        val content = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"내용"}]}]}"""
        val number = owner.post("/api/board/create", mapOf("title" to "큰 파일", "content" to content)).body["number"].asString()

        fun upload(
            name: String,
            bytes: Int,
        ) = owner.upload("/api/board/attachment/upload", number, name, ByteArray(bytes) { 'a'.code.toByte() }).body["id"].asString()
        val big = upload("big.txt", 25 * 1024 * 1024)
        val small = upload("small.txt", 10)
        val slow = (1..4).map { who("slow206$it", Role.OWNER, "직원") }
        val path = "/api/board/attachment/download"
        val sockets =
            slow.map { b ->
                val body = """{"number":"$number","id":"$big","reason":"확인"}""".toByteArray()
                Socket().apply {
                    receiveBufferSize = 4096
                    connect(InetSocketAddress("127.0.0.1", this@ReviewFixTest.port))
                    getOutputStream().write(
                        "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\n".toByteArray() +
                            "Cookie: __Host-sid=${b.cookie}; sid=${b.cookie}\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body,
                    )
                    // 응답이 시작됐다 = 자리를 쥐었다
                    assertEquals("HTTP/1.1 200", String(getInputStream().readNBytes(12)))
                }
            }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val waiting = pool.submit<Int> { owner.postRaw(path, mapOf("number" to number, "id" to small, "reason" to "확인")).first }
            Thread.sleep(500)
            assertFalse(waiting.isDone, "자리가 다 찼는데 기다리지 않았다")
            val t0 = System.nanoTime()
            assertEquals(200, slow[0].post("/api/board/create", mapOf("title" to "쓰기", "content" to content)).status)
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 2000, "기다리는 요청이 DB 쓰기 잠금을 쥐고 있다")
            sockets[0].close()
            assertEquals(200, waiting.get(30, TimeUnit.SECONDS))
        } finally {
            sockets.forEach(Socket::close)
            pool.shutdownNow()
        }
    }
}
