package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.auth.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files

/** BO · 서비스 공지 분리, 긴급 · 일반 팝업, 서비스 차단, BO 차단, 본문 허용 목록 (docs/22. 공지사항.md) */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NoticeBlockTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, Files.createTempDirectory("notice-block-db").resolve("t.db"))
            // 시험마다 여러 계정으로 로그인한다 — 로그인 전 요청 한도(분당 60)에 걸리지 않게 시험에서만 올린다
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
        }

        const val PW = "Test!2026aa"
        const val ANDROID = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        const val BLOCK_DOC =
            """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"점검 중입니다."}]},{"type":"paragraph","content":[{"type":"text","text":"곧 돌아옵니다."}]}]}"""

        const val DOC = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"내용"}]}]}"""
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: org.springframework.jdbc.core.simple.JdbcClient

    private fun who(
        id: String,
        role: Role,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun save(
        b: Browser,
        api: String,
        kind: String = "NORMAL",
        status: String = "PUBLISHED",
        content: String = DOC,
        channels: String = "ALL",
    ) = b.post("$api/save", mapOf("kind" to kind, "status" to status, "title" to "$kind 공지", "content" to content, "popup" to "SHOW", "channels" to channels))

    private fun popups(
        b: Browser,
        headers: Map<String, String> = emptyMap(),
    ) = b
        .post("/api/bo-notice/popup/list", emptyMap<String, Any>(), headers)
        .body
        .values()
        .map { it["number"].asString() }

    private fun block(
        primary: Browser,
        scope: String,
        active: Boolean,
    ) {
        if (scope == "SERVICE") {
            serviceBlock(primary, active)
        } else {
            assertEquals(200, primary.post("/api/block/save", mapOf("scope" to scope, "active" to active, "title" to "점검", "content" to BLOCK_DOC)).status)
        }
    }

    /** 켜기는 한 건 등록, 끄기는 끝나지 않은 차단을 모두 종료 */
    private fun serviceBlock(
        primary: Browser,
        active: Boolean,
    ) {
        if (active) {
            assertEquals(200, primary.post("/api/service-block/save", mapOf("title" to "점검", "content" to BLOCK_DOC)).status)
            return
        }
        for (phase in listOf("ACTIVE", "WAITING")) {
            primary
                .post("/api/service-block/list", mapOf("page" to "1", "size" to "50", "phase" to phase))
                .body["items"]
                .values()
                .forEach { assertEquals(200, primary.post("/api/service-block/stop", mapOf("number" to it["number"].asString())).status) }
        }
    }

    @Test
    fun `공지 — BO 와 서비스가 나뉘고, 팝업은 BO 공지만, 긴급은 닫기만 일반은 오늘 하루`() {
        val owner = who("owner301", Role.OWNER)
        val user = who("user3001", Role.USER)
        val service = save(owner, "/api/service-notice", "URGENT").body["number"].asString()
        assertTrue(service.startsWith("SNT-"))
        assertEquals(404, owner.post("/api/bo-notice/detail", mapOf("number" to service)).status)
        assertFalse(service in popups(user))

        val urgent = save(owner, "/api/bo-notice", "URGENT").body["number"].asString()
        val normal = save(owner, "/api/bo-notice").body["number"].asString()
        val draft = save(owner, "/api/bo-notice", status = "DRAFT").body["number"].asString()
        val android = save(owner, "/api/bo-notice", channels = "ANDROID").body["number"].asString()
        val shown = popups(user)
        assertEquals(urgent, shown.first())
        assertTrue(normal in shown)
        assertFalse(draft in shown || android in shown)
        assertTrue(android in popups(user, mapOf("User-Agent" to ANDROID)))
        assertEquals(404, user.post("/api/bo-notice/detail", mapOf("number" to draft)).status)

        assertEquals(400, user.post("/api/bo-notice/popup/close", mapOf("number" to urgent, "hideToday" to true)).status)
        assertEquals(200, user.post("/api/bo-notice/popup/ack", mapOf("number" to urgent)).status)
        assertEquals(200, user.post("/api/bo-notice/popup/close", mapOf("number" to normal, "hideToday" to true)).status)
        val again = Browser(port).also { assertEquals(200, it.login("user3001", PW).status) }
        val next = popups(again)
        assertTrue(urgent in next)
        assertFalse(normal in next)
        assertEquals(403, again.post("/api/bo-notice/save", mapOf("title" to "t")).status)
    }

    private fun display(
        owner: Browser,
        vararg extra: Pair<String, String>,
    ) = owner.post(
        "/api/bo-notice/save",
        mapOf("kind" to "NORMAL", "status" to "PUBLISHED", "title" to "노출 시험", "content" to DOC, "popup" to "SHOW", "channels" to "ALL") + extra,
    )

    @Test
    fun `노출 — 목록 숨김은 상세 · 팝업까지 내리고, 팝업은 값과 기간을 따른다`() {
        val owner = who("owner305", Role.OWNER)
        val user = who("user3005", Role.USER)

        fun made(vararg extra: Pair<String, String>) = display(owner, *extra).body["number"].asString()

        val hidden = made("listed" to "HIDE")
        val listed =
            user
                .post("/api/bo-notice/list", mapOf("page" to "1", "size" to "10", "kind" to "NORMAL"))
                .body["items"]
                .values()
                .map { it["number"].asString() }
        assertFalse(hidden in listed)
        assertEquals(404, user.post("/api/bo-notice/detail", mapOf("number" to hidden)).status)
        assertEquals(200, owner.post("/api/bo-notice/detail", mapOf("number" to hidden)).status)

        val urgentOff = made("kind" to "URGENT", "popup" to "HIDE")
        val waiting = made("popupStart" to "2099-01-01T00:00")
        val ended = made("popupEnd" to "2000-01-01T00:00")
        val active = made("popupStart" to "2000-01-01T00:00", "popupEnd" to "2099-01-01T00:00")
        val shown = popups(user)
        assertTrue(active in shown)
        listOf(hidden, urgentOff, waiting, ended).forEach { assertFalse(it in shown, it) }

        assertEquals(400, display(owner, "popupStart" to "2026-02-30T10:00").status)
        assertEquals(400, display(owner, "popupEnd" to "내일").status)
        assertEquals(400, display(owner, "popupStart" to "2026-01-02T00:00", "popupEnd" to "2026-01-02T00:00").status)
        assertEquals(400, display(owner, "listed" to "MAYBE").status)
        // 팝업을 띄운 사이 내려간 공지도 닫을 수 있다
        assertEquals(200, user.post("/api/bo-notice/popup/close", mapOf("number" to hidden)).status)
    }

    @Test
    fun `오늘 하루 보지 않기 — 시간이 아니라 한국 날짜가 바뀌면 풀린다`() {
        val owner = who("owner306", Role.OWNER)
        val user = who("user3006", Role.USER)
        val n = display(owner).body["number"].asString()
        assertEquals(200, user.post("/api/bo-notice/popup/close", mapOf("number" to n, "hideToday" to true)).status)
        assertFalse(n in popups(Browser(port).also { assertEquals(200, it.login("user3006", PW).status) }))
        // 기록 시각은 그대로 두고 날짜 표시만 어제로 — 24시간이 지나지 않아도 다시 떠야 한다
        val yesterday =
            "D:" +
                java.time.LocalDate
                    .now(java.time.ZoneId.of("Asia/Seoul"))
                    .minusDays(1)
        jdbc.sql("UPDATE bo_notice_popup_state SET scope_key = ? WHERE number = ? AND scope_key LIKE 'D:%'").params(yesterday, n).update()
        assertTrue(n in popups(Browser(port).also { assertEquals(200, it.login("user3006", PW).status) }))
    }

    @Test
    fun `본문 — 허용 목록 밖은 거절하고 모르는 속성은 저장하지 않는다`() {
        val owner = who("owner302", Role.OWNER)
        val api = "/api/bo-notice"

        fun p(inner: String) = """{"type":"doc","content":[{"type":"paragraph","content":[$inner]}]}"""
        assertEquals(400, save(owner, api, content = """{"type":"doc","content":[{"type":"script","content":[]}]}""").status)
        assertEquals(400, save(owner, api, content = "<img src=x onerror=alert(1)>").status)
        assertEquals(400, save(owner, api, content = p("""{"type":"text","text":"x","marks":[{"type":"link","attrs":{"href":"javascript:alert(1)"}}]}""")).status)
        assertEquals(400, save(owner, api, content = p("""{"type":"text","text":"x","marks":[{"type":"link","attrs":{"href":"data:text/html,x"}}]}""")).status)
        assertEquals(400, save(owner, api, content = """{"type":"doc","content":[{"type":"image","attrs":{"id":"${"a".repeat(32)}"}}]}""").status)
        val link = """{"type":"link","attrs":{"href":"https://example.invalid/","onclick":"evil","target":"_top"}}"""
        val r = save(owner, api, content = p("""{"type":"text","text":"<script>x</script>","onclick":"evil","marks":[$link]}"""))
        assertEquals(200, r.status, r.toString())
        val stored = r.body["content"].asString()
        assertFalse("onclick" in stored || "_top" in stored)
        assertTrue("<script>x</script>" in stored)
    }

    @Test
    fun `차단 분리 — 서비스 차단은 변형 주소까지 서비스 API 만, BO 차단은 BO API 만 막는다`() {
        val primary = who("prime002", Role.PRIMARY_OWNER)
        val user = who("user3007", Role.USER)
        val ping = "/api/service/ping"
        val variants = listOf("/api/service;a=b/ping", "/api/%73ervice/ping", "/%61pi/service/ping", "/api//service/ping", "/api/./service/ping")
        try {
            assertEquals(200, user.post(ping).status)
            block(primary, "SERVICE", true)
            assertEquals("SERVICE_BLOCKED", user.post(ping).code())
            assertEquals("SERVICE_BLOCKED", Browser(port).post(ping).code())
            variants.forEach {
                val r = user.post(it)
                assertTrue(r.status == 400 || r.status == 503, "$it → $r")
            }
            assertEquals(200, user.post("/api/dashboard").status)
            assertEquals(200, user.post("/api/service-notice/list", mapOf("page" to "1", "size" to "10")).status)
            block(primary, "SERVICE", false)

            block(primary, "BO", true)
            assertEquals("BO_BLOCKED", user.post("/api/dashboard").code())
            assertEquals("BO_BLOCKED", user.post("/api/service-notice/list", mapOf("page" to "1", "size" to "10")).code())
            assertEquals(200, user.post(ping).status)
        } finally {
            val p = Browser(port).also { it.login("prime002", PW) }
            block(p, "BO", false)
            block(p, "SERVICE", false)
        }
    }

    @Test
    fun `서비스 차단 기간 — 기간 안에서만 막고, 잘못된 기간은 거절한다`() {
        val primary = who("prime003", Role.PRIMARY_OWNER)
        val user = who("user3008", Role.USER)
        val ping = "/api/service/ping"

        fun period(vararg extra: Pair<String, String>) = primary.post("/api/service-block/save", mapOf("title" to "점검", "content" to BLOCK_DOC) + extra)
        try {
            assertEquals(200, period("startAt" to "2099-01-01T00:00").status)
            assertEquals(200, user.post(ping).status)
            // 지난 시작 일시는 받지 않는다 — 바로 차단하려면 비워 둔다 (docs/22. 공지사항.md §5-13-5)
            assertEquals(400, period("startAt" to "2000-01-01T00:00", "endAt" to "2099-01-01T00:00").status)
            assertEquals(200, period("endAt" to "2099-01-01T00:00").status)
            assertEquals("SERVICE_BLOCKED", user.post(ping).code())
            assertEquals(400, period("endAt" to "2000-01-01T00:00").status)
            assertEquals(400, period("startAt" to "2099-01-02T00:00", "endAt" to "2099-01-01T00:00").status)
            assertEquals(400, period("startAt" to "2026-02-30T10:00").status)
        } finally {
            block(primary, "SERVICE", false)
        }
        assertEquals(200, user.post(ping).status)
    }

    @Test
    fun `서비스 차단 목록 — 여러 건이 겹치면 나중 문구, 종료해도 이력이 남고 끝난 건은 못 고친다`() {
        val primary = who("prime004", Role.PRIMARY_OWNER)
        val owner = who("owner307", Role.OWNER)
        val user = who("user3009", Role.USER)
        val ping = "/api/service/ping"

        fun doc(t: String) = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"$t"}]}]}"""

        fun add(t: String) = primary.post("/api/service-block/save", mapOf("title" to t, "content" to doc(t))).body["number"].asString()

        assertEquals(403, owner.post("/api/service-block/list", mapOf("page" to "1", "size" to "10")).status)
        try {
            val a = add("먼저")
            val b = add("나중")
            assertEquals("나중", user.post(ping).message())
            assertEquals(200, primary.post("/api/service-block/stop", mapOf("number" to b)).status)
            assertEquals("먼저", user.post(ping).message())
            assertEquals(200, primary.post("/api/service-block/stop", mapOf("number" to a)).status)
            assertEquals(200, user.post(ping).status)
            val kept =
                primary
                    .post("/api/service-block/list", mapOf("page" to "1", "size" to "10", "phase" to "STOPPED"))
                    .body["items"]
                    .values()
                    .map { it["number"].asString() }
            assertTrue(a in kept && b in kept)
            assertEquals(400, primary.post("/api/service-block/save", mapOf("number" to a, "title" to "변경", "content" to doc("변경"))).status)
            assertEquals(400, primary.post("/api/service-block/stop", mapOf("number" to a)).status)

            assertEquals(403, owner.post("/api/service-block/delete", mapOf("number" to a)).status)
            assertEquals(200, primary.post("/api/service-block/delete", mapOf("number" to a)).status)
            assertEquals(404, primary.post("/api/service-block/detail", mapOf("number" to a)).status)
            val running = add("진행")
            assertFalse(running == a, "지운 번호를 다시 쓰면 안 된다")
            assertEquals(400, primary.post("/api/service-block/delete", mapOf("number" to running)).status)
            assertEquals("진행", user.post(ping).message())
        } finally {
            block(primary, "SERVICE", false)
        }
    }

    @Test
    fun `공지 여러 건 — 기간이 겹치면 모두 팝업에 나온다`() {
        val owner = who("owner308", Role.OWNER)
        val user = who("user3010", Role.USER)
        val period = arrayOf("popupStart" to "2000-01-01T00:00", "popupEnd" to "2099-01-01T00:00")
        val first = display(owner, *period).body["number"].asString()
        val second = display(owner, *period).body["number"].asString()
        val shown = popups(user)
        assertTrue(first in shown && second in shown)
    }

    @Test
    fun `업무 번호 — 삭제한 뒤 새로 만들어도 겹치지 않고 지운 번호를 다시 쓰지 않는다`() {
        val owner = who("owner309", Role.OWNER)

        fun check(
            create: () -> Browser.Res,
            delete: (String) -> Browser.Res,
        ) {
            val first = create().body["number"].asString()
            val second = create().body["number"].asString()
            assertEquals(200, delete(first).status)
            val third = create()
            assertEquals(200, third.status, third.toString())
            assertEquals(200, delete(third.body["number"].asString()).status)
            val fourth = create()
            assertEquals(200, fourth.status, fourth.toString())
            val used = setOf(first, second, third.body["number"].asString(), fourth.body["number"].asString())
            assertEquals(4, used.size, used.toString())
        }
        for (api in listOf("/api/bo-notice", "/api/service-notice")) {
            check({ save(owner, api) }, { owner.post("$api/delete", mapOf("number" to it)) })
        }
        check(
            { owner.post("/api/board/create", mapOf("title" to "번호 시험 ${System.nanoTime()}", "content" to DOC)) },
            { owner.post("/api/board/delete", mapOf("number" to it)) },
        )
        val customer =
            mapOf(
                "name" to "번호시험",
                "rrn" to "740421-1234567",
                "phone" to "010-1234-5678",
                "grade" to "VIP",
                "joinedOn" to "2026-10-30",
                "vip" to true,
                "limitAmount" to "1000.50",
            )
        check(
            { owner.post("/api/customer/create", customer + ("phone" to "010-1234-${(1000..9999).random()}")) },
            { owner.post("/api/customer/delete", mapOf("number" to it)) },
        )
    }

    @Test
    fun `업무 번호 — 날이 바뀌어도 한 해 동안 이어서 센다`() {
        val owner = who("owner310", Role.OWNER)

        fun create() = owner.post("/api/board/create", mapOf("title" to "연도 번호 ${System.nanoTime()}", "content" to DOC)).body["number"].asString()
        val first = create()
        val year = first.substring(0, "BRD-U26".length)
        val seq = first.takeLast(6).toInt()
        // 같은 해 다른 날 번호로 바꿔 둔다 — 그날 처음 발급해도 1부터가 아니라 이어서 나와야 한다
        jdbc.sql("UPDATE board SET number = ? WHERE number = ?").params("$year" + "0101-N" + (seq + 50).toString().padStart(6, '0'), first).update()
        jdbc.sql("DELETE FROM bo_number_seq WHERE head = ?").param(year).update()
        val next = create()
        assertEquals((seq + 51).toString().padStart(6, '0'), next.takeLast(6), next)
        assertEquals(first.substring(0, first.length - 6), next.substring(0, next.length - 6), "날짜 부분은 발급한 날 그대로")
    }

    @Test
    fun `차단 — 서비스 차단은 BO 를 막지 않고, BO 차단은 owner 이상만 통과`() {
        val primary = who("prime001", Role.PRIMARY_OWNER)
        val owner = who("owner303", Role.OWNER)
        val user = who("user3003", Role.USER)
        assertEquals(403, owner.post("/api/block/save", mapOf("scope" to "SERVICE", "active" to true, "title" to "t", "message" to "m")).status)
        try {
            block(primary, "SERVICE", true)
            val blocked = Browser(port).post("/api/service/anything", mapOf("a" to "b"))
            assertEquals(503, blocked.status)
            assertEquals("SERVICE_BLOCKED", blocked.code())
            assertEquals("점검 중입니다.\n곧 돌아옵니다.", blocked.message())
            assertEquals(200, user.post("/api/dashboard").status)
            block(primary, "SERVICE", false)
            assertEquals(404, Browser(port).post("/api/service/anything", mapOf("a" to "c")).status)

            block(primary, "BO", true)
            assertEquals("BO_BLOCKED", Browser(port).post("/api/health").body["access"].asString())
            assertEquals("BO_BLOCKED", user.post("/api/dashboard").code())
            assertEquals(200, owner.post("/api/dashboard").status)
            assertEquals(200, primary.post("/api/dashboard").status)
            // 비밀번호가 틀리면 등급과 상관없이 같은 응답 — 어느 ID 가 primary-owner 인지 드러나지 않는다
            assertEquals("LOGIN_FAILED", Browser(port).login("user3003", "Wrong!2026aa").code())
            assertEquals("LOGIN_FAILED", Browser(port).login("prime001", "Wrong!2026aa").code())
            assertEquals("BO_BLOCKED", Browser(port).login("user3003", PW).code())
            assertEquals(200, Browser(port).login("prime001", PW).status)
            assertEquals(200, Browser(port).login("owner303", PW).status)
        } finally {
            val p = Browser(port).also { it.login("prime001", PW) }
            block(p, "BO", false)
            block(p, "SERVICE", false)
        }
        assertEquals(null, Browser(port).post("/api/health").body["access"])
        assertEquals(200, user.post("/api/dashboard").status)
    }
}
