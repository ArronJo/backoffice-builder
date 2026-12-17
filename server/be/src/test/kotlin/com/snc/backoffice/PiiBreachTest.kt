package com.snc.backoffice

import backoffice.crypto.Hmac
import backoffice.crypto.KeyFiles
import backoffice.crypto.TestKeyFiles
import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.auth.Role
import backoffice.server.config.BackofficeProperties
import backoffice.server.service.ServiceAuth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * 개인정보 유출 공지 — 법정 항목 검사 · 게시 30일 · 삭제 금지 · 대상자 암호화 저장 · 원문 가림 · 통지 기록 ·
 * 서비스 서버 간 API 서명 (개인정보 보호법 제34조 · 시행령 제39조, 사용자 결정 2026-12-07)
 */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PiiBreachTest {
    companion object {
        private lateinit var serviceKey: Path

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            val dir = TestKeys.register(r, Files.createTempDirectory("pii-breach-db").resolve("t.db"))
            serviceKey = TestKeyFiles.secret(dir, "service-api-hmac-sha384.key", KeyFiles.Purpose.SERVICE_API)
            r.add("backoffice.keys.service-api") { serviceKey.toString() }
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
        }

        const val PW = "Test!2026aa"

        fun doc(text: String) = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"$text"}]}]}"""
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var props: BackofficeProperties

    @Autowired lateinit var service: ServiceAuth

    private fun who(
        id: String,
        role: Role,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun full(
        title: String,
        extra: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> =
        mapOf(
            "kind" to "LEAK",
            "title" to title,
            "items" to listOf("이름", "휴대폰 번호", "이메일"),
            "occurred" to doc("2026-12-01 외부 침입"),
            "selfHelp" to doc("비밀번호를 바꾸세요"),
            "response" to doc("접속 경로 차단"),
            "contact" to doc("개인정보보호팀 02-000-0000"),
            "rights" to doc("손해배상 청구 · 분쟁조정 신청"),
            "knownAt" to "2026-12-01T09:00",
        ) + extra

    /** 서비스 서버처럼 서명해서 부른다 */
    private fun signed(
        path: String,
        body: String,
        at: Instant = Instant.now(),
        b: Browser = Browser(port),
    ): Browser.Res {
        val mac = Hmac(KeyFiles.readSecret(serviceKey, KeyFiles.Purpose.SERVICE_API, needsKid = false, bytes = 48))
        val ts = at.epochSecond.toString()
        val nonce =
            java.util.UUID
                .randomUUID()
                .toString()
        val sig = mac.macHex(ServiceAuth.payload(ts, nonce, path, body.toByteArray(Charsets.UTF_8)).toByteArray(Charsets.UTF_8))
        return b.postJson(path, body, mapOf(ServiceAuth.TIMESTAMP_HEADER to ts, ServiceAuth.NONCE_HEADER to nonce, ServiceAuth.SIGNATURE_HEADER to sig))
    }

    @Test
    fun `게시 — 법정 항목이 빠지면 거절하고 30일 전에는 내리거나 지울 수 없다`() {
        val owner = who("breach-owner", Role.OWNER)
        val draft = owner.post("/api/pii-breach/save", mapOf("kind" to "LEAK", "title" to "빈 공지"))
        assertEquals(200, draft.status, draft.toString())
        val n0 = draft.body["number"].asString()
        val miss = owner.post("/api/pii-breach/publish", mapOf("number" to n0))
        assertEquals(400, miss.status)
        assertTrue(miss.message()!!.contains("시점과 경위") && miss.message()!!.contains("법적 권리"), miss.toString())
        assertEquals(200, owner.post("/api/pii-breach/delete", mapOf("number" to n0)).status)

        val saved = owner.post("/api/pii-breach/save", full("회원 정보 유출 안내"))
        val n = saved.body["number"].asString()
        assertTrue(n.startsWith("PBR-"), n)
        val pub = owner.post("/api/pii-breach/publish", mapOf("number" to n))
        assertEquals(200, pub.status, pub.toString())
        assertEquals("POSTING", pub.body["state"].asString())
        assertEquals(400, owner.post("/api/pii-breach/take-down", mapOf("number" to n)).status)
        assertEquals(400, owner.post("/api/pii-breach/delete", mapOf("number" to n)).status)
        // 종료 = 시작 + 게시 일수(기본 30). 30일 미만 · 숫자 아님은 거절, 늘리면 종료도 따라간다
        val start = java.time.LocalDateTime.parse(pub.body["postStart"].asString())
        assertEquals("30", pub.body["postDays"].asString())
        assertEquals(start.plusDays(30).toString(), pub.body["postEnd"].asString())
        assertEquals(400, owner.post("/api/pii-breach/save", full("고침", mapOf("number" to n, "postDays" to "29"))).status)
        assertEquals(400, owner.post("/api/pii-breach/save", full("고침", mapOf("number" to n, "postDays" to "abc"))).status)
        val longer = owner.post("/api/pii-breach/save", full("고침", mapOf("number" to n, "postDays" to "45")))
        assertEquals(200, longer.status, longer.toString())
        assertEquals(start.plusDays(45).toString(), longer.body["postEnd"].asString())
        // 게시한 공지의 항목은 뺄 수 없다
        assertEquals(400, owner.post("/api/pii-breach/save", full("고침", mapOf("number" to n, "items" to listOf("이름")))).status)

        // 31일 전에 게시한 것으로 돌리면 내릴 수 있다
        jdbc.sql("UPDATE bo_pii_breach SET post_start = '2026-01-01T00:00' WHERE number = ?").param(n).update()
        val down = owner.post("/api/pii-breach/take-down", mapOf("number" to n))
        assertEquals(200, down.status, down.toString())
        assertEquals("TAKEN_DOWN", down.body["state"].asString())
        assertEquals(400, owner.post("/api/pii-breach/save", full("고침", mapOf("number" to n))).status)
    }

    @Test
    fun `권한 — owner 미만은 쓸 수 없다`() {
        val user = who("breach-user", Role.USER)
        assertEquals(403, user.post("/api/pii-breach/list", mapOf("page" to "1", "size" to "10")).status)
        assertEquals(403, user.post("/api/pii-breach/save", full("x")).status)
    }

    @Test
    fun `대상자 — 암호화해 저장하고 가려서 보이며 통지한 사람은 지울 수 없다`() {
        val owner = who("breach-owner2", Role.OWNER)
        val n = owner.post("/api/pii-breach/save", full("대상자 시험")).body["number"].asString()
        val add =
            owner.post(
                "/api/pii-breach/subject/add",
                mapOf(
                    "number" to n,
                    "subject" to mapOf("memberNo" to "M-0001", "name" to "홍길동", "phone" to "010-1234-5678", "email" to "hong@example.com", "items" to listOf("이름")),
                ),
            )
        assertEquals(200, add.status, add.toString())
        // 같은 회원번호는 다시 넣지 않는다
        assertEquals(400, owner.post("/api/pii-breach/subject/add", mapOf("number" to n, "subject" to mapOf("memberNo" to "M-0001"))).status)
        // 공지에 없는 항목 · 틀린 줄은 줄 번호로 알리고 그 묶음은 넣지 않는다
        val bad =
            owner.post(
                "/api/pii-breach/subject/import",
                mapOf("number" to n, "firstLine" to "2", "rows" to listOf(mapOf("memberNo" to "M-0002"), mapOf("memberNo" to "M-0003", "items" to listOf("주민등록번호")))),
            )
        assertEquals(400, bad.status)
        assertTrue(bad.message()!!.startsWith("3번째 줄"), bad.toString())
        val ok =
            owner.post(
                "/api/pii-breach/subject/import",
                mapOf("number" to n, "rows" to listOf(mapOf("memberNo" to "M-0002"), mapOf("memberNo" to "M-0002"), mapOf("memberNo" to "M-0001"), mapOf("memberNo" to "M-0004"))),
            )
        assertEquals(200, ok.status, ok.toString())
        assertEquals("2", ok.body["added"].asString())
        assertEquals("2", ok.body["duplicated"].asString())

        // DB 에는 암호문(BLOB)만
        val stored =
            jdbc
                .sql("SELECT typeof(member_no), typeof(name), length(member_no) FROM bo_pii_breach_subject WHERE breach_number = ? ORDER BY id LIMIT 1")
                .param(n)
                .query {
                    rs,
                    _,
                    ->
                    Triple(rs.getString(1), rs.getString(2), rs.getInt(3))
                }.single()
        assertEquals("blob", stored.first)
        assertEquals("blob", stored.second)
        assertTrue(stored.third >= 30)

        val list = owner.post("/api/pii-breach/subject/list", mapOf("number" to n, "page" to "1", "size" to "10"))
        assertEquals(200, list.status, list.toString())
        val first = list.body["items"][0]
        assertNotEquals("홍길동", first["name"].asString())
        assertNotEquals("010-1234-5678", first["phone"].asString())
        assertEquals(listOf("이름"), first["items"].values().map { it.asString() })
        // 회원번호로 찾기 — 같은 값만
        assertEquals("1", owner.post("/api/pii-breach/subject/list", mapOf("number" to n, "memberNo" to "M-0004", "page" to "1", "size" to "10")).body["total"].asString())

        val id = first["id"].asString()
        // 게시 전에는 통지를 기록할 수 없다
        assertEquals(400, owner.post("/api/pii-breach/subject/notify", mapOf("number" to n, "ids" to listOf(id), "method" to "SMS", "result" to "DONE")).status)
        assertEquals(200, owner.post("/api/pii-breach/publish", mapOf("number" to n)).status)
        val notify = owner.post("/api/pii-breach/subject/notify", mapOf("number" to n, "ids" to listOf(id), "method" to "SMS", "result" to "DONE"))
        assertEquals(200, notify.status, notify.toString())
        val detail = owner.post("/api/pii-breach/subject/detail", mapOf("id" to id))
        assertEquals("DONE", detail.body["notifyResult"].asString())
        assertEquals(n, detail.body["breachNumber"].asString())
        assertEquals(400, owner.post("/api/pii-breach/subject/delete", mapOf("id" to id)).status)
        assertEquals("1", owner.post("/api/pii-breach/detail", mapOf("number" to n)).body["notified"].asString())
    }

    @Test
    fun `서비스 서버 간 API — 서명이 맞아야 하고 게시 중 공지와 본인 조회만 준다`() {
        val owner = who("breach-owner3", Role.OWNER)
        val n = owner.post("/api/pii-breach/save", full("서비스 조회 시험")).body["number"].asString()
        owner.post("/api/pii-breach/subject/add", mapOf("number" to n, "subject" to mapOf("memberNo" to "SVC-77", "items" to listOf("이메일"))))
        val draft = owner.post("/api/pii-breach/save", full("임시저장은 안 보임")).body["number"].asString()
        owner.post("/api/pii-breach/subject/add", mapOf("number" to draft, "subject" to mapOf("memberNo" to "SVC-77")))

        val page = """{"page":"1","size":"10"}"""
        // 서명 없음 · 틀린 서명 · 지난 시각 · BO 세션만 → 401
        assertEquals(401, Browser(port).postJson("/api/service/pii-breach/list", page).status)
        assertEquals(
            401,
            Browser(port)
                .postJson(
                    "/api/service/pii-breach/list",
                    page,
                    mapOf(
                        ServiceAuth.TIMESTAMP_HEADER to Instant.now().epochSecond.toString(),
                        ServiceAuth.NONCE_HEADER to "n".repeat(32),
                        ServiceAuth.SIGNATURE_HEADER to "0".repeat(64),
                    ),
                ).status,
        )
        assertEquals(401, signed("/api/service/pii-breach/list", page, Instant.now().minusSeconds(ServiceAuth.WINDOW_SECONDS + 60)).status)
        assertEquals(401, owner.postJson("/api/service/pii-breach/list", page).status)
        // 서명을 다른 본문에 옮겨 쓰면 거절
        val ts = Instant.now().epochSecond.toString()
        val mac = Hmac(KeyFiles.readSecret(serviceKey, KeyFiles.Purpose.SERVICE_API, needsKid = false, bytes = 48))
        val once = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val sigOfPage = mac.macHex(ServiceAuth.payload(ts, once, "/api/service/pii-breach/list", page.toByteArray()).toByteArray())
        val headers = mapOf(ServiceAuth.TIMESTAMP_HEADER to ts, ServiceAuth.NONCE_HEADER to once, ServiceAuth.SIGNATURE_HEADER to sigOfPage)
        assertEquals(
            401,
            Browser(port)
                .postJson(
                    "/api/service/pii-breach/list",
                    """{"page":"2","size":"10"}""",
                    headers,
                ).status,
        )
        // 같은 요청을 다시 보내면(재전송) 한 번만 받는다. 1회용 값이 없으면 거절
        assertEquals(200, Browser(port).postJson("/api/service/pii-breach/list", page, headers).status)
        assertEquals(409, Browser(port).postJson("/api/service/pii-breach/list", page, headers).status)
        assertEquals(401, Browser(port).postJson("/api/service/pii-breach/list", page, headers - ServiceAuth.NONCE_HEADER).status)
        // 서비스 서명으로 BO API 를 부를 수 없다
        assertEquals(401, signed("/api/pii-breach/list", page).status)

        // 게시 전 — 목록에 없고 본인 조회도 없다
        assertFalse(signed("/api/service/pii-breach/list", page).body["items"].values().any { it["number"].asString() == n })
        assertEquals("false", signed("/api/service/pii-breach/lookup", """{"memberNo":"SVC-77"}""").body["found"].asString())

        // 본인 조회 버튼 — 켜면 주소가 있어야 하고, https 나 / 경로만 받는다
        fun lookup(url: String?) = owner.post("/api/pii-breach/save", full("서비스 조회 시험", mapOf("number" to n, "lookupOn" to true, "lookupUrl" to url)))
        assertEquals(400, lookup(null).status)
        assertEquals(400, lookup("javascript:alert(1)").status)
        assertEquals(400, lookup("http://example.com/x").status)
        assertEquals(400, lookup("//evil.example/x").status)
        assertEquals(400, lookup("/\\evil.example/x").status)
        assertEquals(200, lookup("/my/privacy/breach").status)
        assertEquals(200, owner.post("/api/pii-breach/publish", mapOf("number" to n)).status)
        val list = signed("/api/service/pii-breach/list", page)
        assertEquals(200, list.status, list.toString())
        assertTrue(list.body["items"].values().any { it["number"].asString() == n })
        val detail = signed("/api/service/pii-breach/detail", """{"number":"$n"}""")
        assertEquals(200, detail.status, detail.toString())
        val keys = detail.body["sections"].values().map { it["key"].asString() }
        assertEquals(listOf("items", "occurred", "selfHelp", "response", "contact", "rights"), keys)
        assertEquals("/my/privacy/breach", detail.body["lookup"]["url"].asString())
        assertEquals("내 개인정보 유출 여부 조회하기", detail.body["lookup"]["label"].asString())
        assertEquals(404, signed("/api/service/pii-breach/detail", """{"number":"$draft"}""").status)

        val me = signed("/api/service/pii-breach/lookup", """{"memberNo":"SVC-77"}""")
        assertEquals(200, me.status, me.toString())
        assertEquals("true", me.body["found"].asString())
        assertEquals(1, me.body["items"].size())
        assertEquals(n, me.body["items"][0]["number"].asString())
        assertEquals(listOf("이메일"), me.body["items"][0]["items"].values().map { it.asString() })
        assertEquals("false", signed("/api/service/pii-breach/lookup", """{"memberNo":"NOBODY"}""").body["found"].asString())

        // 감사 로그에 회원번호 원문이 없다
        fun audit(like: String) =
            jdbc
                .sql("SELECT (SELECT COUNT(*) FROM bo_audit_outbox WHERE record LIKE ?) + (SELECT COUNT(*) FROM bo_audit_chain WHERE record LIKE ?)")
                .params(like, like)
                .query(Long::class.java)
                .single()
        assertTrue(audit("%PII_BREACH_LOOKUP%") >= 3)
        assertEquals(0L, audit("%SVC-77%"))
    }

    @Test
    fun `1회용 값 — 서버가 여러 대여도 · 다시 띄워도 같은 값을 두 번 받지 않고, 창이 지난 값은 지운다`() {
        val nonce = "multi-server-" + System.nanoTime().toString(16)
        val now = Instant.now()
        assertTrue(service.firstUse(nonce, now))
        // 같은 DB 를 보는 다른 서버(또는 다시 띄운 서버) — 서버 메모리가 아니라 DB 로 판정한다
        val other = ServiceAuth(props, jdbc)
        assertFalse(other.firstUse(nonce, now.plusSeconds(1)), "다른 서버가 같은 1회용 값을 받았다")
        assertFalse(service.firstUse(nonce, now.plusSeconds(2)))
        // 형식이 틀린 값은 기록하지 않는다
        assertFalse(service.firstUse("short", now))
        // 창(600초)이 지나면 지운다 — 그때는 시각 검사(verify)가 먼저 거절한다
        assertTrue(other.firstUse("later-" + System.nanoTime().toString(16), now.plusSeconds(2 * ServiceAuth.WINDOW_SECONDS + 1)))
        assertEquals(
            0L,
            jdbc
                .sql("SELECT COUNT(*) FROM bo_service_nonce WHERE nonce = ?")
                .param(nonce)
                .query(Long::class.java)
                .single(),
        )
    }
}
