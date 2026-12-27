package backoffice.it

import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.access.IpBlockList
import backoffice.server.cli.UnblockIp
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
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path

/** IP 자동 차단 — 기준을 넘으면 관리자가 풀 때까지 화면 · API 를 막는다 (docs/01. 접근 통제.md §2) */
@SpringBootTest(classes = [TestApp::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IpBlockTest {
    companion object {
        private val db: Path = Files.createTempDirectory("bo-block").resolve("t.db")

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, db, autoBlock = true)
            // 127.0.0.1 을 신뢰 프록시로 두고 X-Forwarded-For 로 시험마다 다른 IP 에서 온 것처럼 부른다
            r.add("backoffice.access.allow") { "127.0.0.1,::1,10.50.0.0/16" }
            r.add("backoffice.access.trusted-proxies") { "127.0.0.1" }
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
            // 로그인 대입이 연타로 먼저 걸리지 않게 연타 창을 좁힌다 — 로그인 한 번은 비밀번호 해시 때문에 이보다 길다
            r.add("backoffice.access.block.burst-millis") { "300" }
            r.add("backoffice.access.block.login-failures") { "5" }
        }
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var blocks: IpBlockList

    private fun from(ip: String) = mapOf("X-Forwarded-For" to ip)

    private fun gate(ip: String): HttpResponse<String> =
        HttpClient.newHttpClient().send(
            HttpRequest
                .newBuilder(URI.create("http://127.0.0.1:$port/ip-check"))
                .header("X-Forwarded-For", ip)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun reason(ip: String) =
        jdbc
            .sql("SELECT reason FROM bo_ip_block WHERE entry = ?")
            .param(ip)
            .query(String::class.java)
            .optional()
            .orElse(null)

    private fun blockRecord(ip: String) =
        jdbc
            .sql("SELECT record FROM bo_audit_outbox UNION ALL SELECT record FROM bo_audit_chain")
            .query(String::class.java)
            .list()
            .filterNotNull()
            .singleOrNull { "\"IP_BLOCK\"" in it && "\"$ip\"" in it }

    @Test
    fun `같은 API 연타 — 막히면 API 는 IP_BLOCKED, 화면 확인은 403 · 접속 IP · 차단 시각, 다른 IP 는 그대로`() {
        val ip = "10.50.1.1"
        val b = Browser(port, spaceRepeats = false)
        val statuses = (1..10).map { b.post("/api/auth/registration/status", mapOf("n" to "$it"), from(ip)).status }
        assertEquals(403, statuses.last(), statuses.toString())
        assertEquals("BURST", reason(ip))
        val rec = blockRecord(ip)!!
        assertTrue("system:ip-block" in rec && "\"reason\":\"BURST\"" in rec, rec)

        val again = b.post("/api/health", headers = from(ip))
        assertEquals("IP_BLOCKED", again.code(), again.toString())
        assertEquals("이 위치(IP)의 접속이 차단되었습니다. 관리자에게 문의하세요.", again.message())
        val g = gate(ip)
        assertEquals(403, g.statusCode())
        assertTrue("\"code\":\"BLOCKED\"" in g.body() && "\"ip\":\"$ip\"" in g.body() && "\"blockedAt\":\"" in g.body(), g.body())
        assertFalse("BURST" in g.body(), "사유는 싣지 않는다")
        assertEquals(204, gate("10.50.1.2").statusCode())

        // 비상 도구로 푼다 (§2-7)
        UnblockIp.main(arrayOf(db.toString(), ip))
        blocks.refresh()
        assertFalse(blocks.isBlocked(ip))
        assertEquals(204, gate(ip).statusCode())
    }

    @Test
    fun `로그인 대입 — ID 를 바꿔 가며 틀려도 IP 로 합산해 막는다`() {
        val ip = "10.50.2.2"
        val b = Browser(port)
        val codes =
            (1..6).map {
                b.post("/api/auth/login", mapOf("loginId" to "guess00$it", "sealed" to b.seal("/api/auth/login", mapOf("password" to "Wrong!2026aa"))), from(ip)).code()
            }
        assertEquals("IP_BLOCKED", codes.last(), codes.toString())
        assertEquals("LOGIN_FAILURES", reason(ip))
    }

    @Test
    fun `차단 IP 는 본문을 기다리지 않고 거절한다`() {
        val ip = "10.50.4.4"
        jdbc.sql("INSERT INTO bo_ip_block (entry, reason, detail, created_by, created_at) VALUES (?, 'ADMIN', '시험', 't', '2026-12-27T00:00:00.000Z')").param(ip).update()
        blocks.refresh()
        java.net.Socket("127.0.0.1", port).use { s ->
            // 본문 1,000,000 바이트를 보내겠다고만 하고 보내지 않는다 — 본문을 읽는 서버는 여기서 기다린다
            s.soTimeout = 5_000
            s.getOutputStream().write(
                "POST /api/health HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Forwarded-For: $ip\r\nContent-Type: application/json\r\nContent-Length: 1000000\r\n\r\n{".toByteArray(),
            )
            assertEquals("HTTP/1.1 403", s.getInputStream().readNBytes(12).decodeToString())
        }
    }

    @Test
    fun `화면이 만들지 않는 요청 — 따옴표 없는 숫자를 거듭 보내면 막는다`() {
        val ip = "10.50.3.3"
        val b = Browser(port)
        val codes = (1..6).map { b.postJson("/api/auth/registration/status", "{\"n\":$it}", from(ip)).code() }
        assertEquals(List(5) { "NUMBER_NOT_STRING" } + "IP_BLOCKED", codes)
        assertEquals("ABNORMAL", reason(ip))
    }
}
