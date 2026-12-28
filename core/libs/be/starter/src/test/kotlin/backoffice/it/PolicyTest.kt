package backoffice.it

import backoffice.crypto.Digests
import backoffice.crypto.KeyFiles
import backoffice.crypto.TestKeyFiles
import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.audit.AuditWriter
import backoffice.server.audit.ChainChecks
import backoffice.server.audit.ChainWorker
import backoffice.server.auth.AuthController
import backoffice.server.auth.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * 공통 라이브러리 정책을 실제 HTTP 로 확인한다 — 차례대로 이어진다 (최초 등록 → 계정 → 로그인 → 개인정보 → 감사 로그).
 */
@SpringBootTest(classes = [TestApp::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
@Suppress("LargeClass") // 등록 → 계정 → 권한 순서로 이어지는 통합 시험이라 나누면 앞 단계를 다시 만들어야 한다
class PolicyTest {
    companion object {
        private val db: Path = Files.createTempDirectory("bo-it").resolve("t.db")
        private lateinit var keyDir: Path

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            // 페퍼 둘 — kid 1(파일에 kid 없음) · kid 2, 새 해시는 kid 2 (docs/10. 암호화/04. 비밀번호 해시.md §4-3)
            keyDir = TestKeys.register(r, db, extraPepperKids = listOf(2), pepperActiveKid = 2)
            r.add("backoffice.access.trusted-proxies") { "127.0.0.1" }
            r.add("backoffice.geo.db") { db.parent.resolve("ip-geo.db").toString() }
            // 시험은 한 IP 에서 많이 부른다 — 요청 횟수 제한 자체는 RateLimitTest 가 본다
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
        }

        const val PO_PW = "Primary!2026a"
        const val USER_PW = "UserPass!2026"
        val temps = mutableMapOf<String, String>()
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var worker: ChainWorker

    @Autowired lateinit var checks: ChainChecks

    @Autowired lateinit var writer: AuditWriter

    @Autowired lateinit var txm: PlatformTransactionManager

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var auth: AuthController

    @Autowired lateinit var batches: backoffice.server.account.AccountBatches

    /** 설정 밖 페퍼로 만든 해시 — 시험이 따로 읽는다 */
    private fun hasherOf(
        file: Path,
        kid: Int,
    ) = PasswordHasher(listOf(KeyFiles.readSecret(file, KeyFiles.Purpose.PASSWORD_PEPPER, false, PasswordHasher.LEGACY_KID, bytes = 48)), kid)

    private fun hashOf(id: String) =
        jdbc
            .sql("SELECT password_hash FROM bo_account WHERE login_id = ?")
            .param(id)
            .query(String::class.java)
            .single()

    private fun changePw(
        b: Browser,
        current: String,
        next: String,
    ) = b.post("/api/password/change", mapOf("sealed" to b.seal("/api/password/change", mapOf("current" to current, "next" to next, "confirm" to next))))

    private fun knownCode(code: String) = jdbc.sql("UPDATE bo_registration_code SET code_hash = ? WHERE id = 1").param(Digests.sha384(code.toByteArray())).update()

    private fun po() = Browser(port).also { assertEquals(200, it.login("chief01", PO_PW).status) }

    @Test
    @Order(1)
    fun `최초 등록 — 임시번호 5회 · 비밀번호 확인 · 규칙 · 등록 뒤에는 닫힌다`() {
        val b = Browser(port)
        assertEquals("REGISTER", b.post("/api/auth/registration/status").body["mode"].asString())
        knownCode("Abcd1234")

        fun register(
            code: String,
            pw: String,
            confirm: String = pw,
        ) = b.post(
            "/api/auth/registration",
            mapOf(
                "loginId" to "Chief01",
                "employeeNo" to "E0001",
                "name" to "홍길동",
                "sealed" to b.seal("/api/auth/registration", mapOf("code" to code, "password" to pw, "confirm" to confirm)),
            ),
        )
        assertEquals("임시번호가 맞지 않습니다. (남은 횟수 4회)", register("Wrong123", PO_PW).message())
        assertEquals("비밀번호 확인이 일치하지 않습니다.", register("Abcd1234", PO_PW, "x").message())
        assertTrue(register("Abcd1234", "short").message()!!.startsWith("비밀번호 규칙"))
        val ok = register("Abcd1234", PO_PW)
        assertEquals(200, ok.status, ok.toString())
        assertEquals(null, Browser(port).post("/api/auth/registration/status").body["mode"]?.takeIf { !it.isNull })
        assertEquals("PRIMARY-OWNER", jdbc.sql("SELECT dept_code FROM bo_account WHERE login_id = 'chief01'").query(String::class.java).single())
    }

    @Test
    @Order(2)
    fun `계정 생성 — 임시 비밀번호는 한 번만, 비밀번호 변경만 쓸 수 있고 재사용은 막힌다`() {
        val po = po()
        for ((id, role) in listOf("staff001" to "USER", "appr0001" to "APPROVER", "owner001" to "OWNER", "audit001" to "AUDITOR")) {
            val r = po.post("/api/users/create", mapOf("loginId" to id, "employeeNo" to "E-$id", "name" to "김연화", "deptCode" to "D1", "role" to role))
            assertEquals(200, r.status, r.toString())
            // 사용자 관리 화면의 이름은 가리지 않는다 (사용자 결정, 2026-12-22)
            assertEquals("김연화", r.body["account"]["name"].asString())
            temps[id] = r.body["tempPassword"].asString()
        }
        // 금지어 + 숫자 꼴은 막고, 글자가 붙으면 받는다. 대소문자는 가리지 않는다 (docs/05. 계정 그룹.md §4-5)
        for (bad in listOf("admin", "Admin01", "test123", "root0000")) {
            val r = po.post("/api/users/create", mapOf("loginId" to bad, "employeeNo" to "E-$bad", "name" to "김연화", "deptCode" to "D1", "role" to "USER"))
            assertEquals("admin · test 처럼 쉽게 추측되는 ID 는 쓸 수 없습니다. 다른 ID 를 입력하세요.", r.message(), "$bad $r")
        }
        assertEquals(
            "ID 는 영문 · 숫자 5 ~ 20자입니다.",
            po
                .post(
                    "/api/users/create",
                    mapOf(
                        "loginId" to "a".repeat(21),
                        "employeeNo" to "E-x",
                        "name" to "김",
                        "deptCode" to "D1",
                        "role" to "USER",
                    ),
                ).message(),
        )
        assertEquals(
            "쓸 수 없는 부서 코드입니다.",
            po
                .post(
                    "/api/users/create",
                    mapOf(
                        "loginId" to "xuser01",
                        "employeeNo" to "E",
                        "name" to "a",
                        "deptCode" to "primary-owner",
                        "role" to "USER",
                    ),
                ).message(),
        )
        // 임시 비밀번호는 감사 로그에 없다 (docs/04. 비밀번호.md §5-3)
        worker.tick()
        val all =
            jdbc
                .sql("SELECT record FROM bo_audit_chain")
                .query(String::class.java)
                .list()
                .joinToString()
        assertTrue(temps.values.none { it in all })

        for ((id, temp) in temps) {
            val b = Browser(port)
            assertEquals(true, b.login(id, temp).body["mustChangePassword"].asBoolean())
            assertEquals("PASSWORD_CHANGE_REQUIRED", b.post("/api/thing/list").code())
            val reuse = b.post("/api/password/change", mapOf("sealed" to b.seal("/api/password/change", mapOf("current" to temp, "next" to temp, "confirm" to temp))))
            assertEquals(400, reuse.status)
            val before = b.cookie
            val ch = b.post("/api/password/change", mapOf("sealed" to b.seal("/api/password/change", mapOf("current" to temp, "next" to USER_PW, "confirm" to USER_PW))))
            assertEquals(200, ch.status, ch.toString())
            assertTrue(b.cookie != null && b.cookie != before)
        }
    }

    @Test
    @Order(3)
    fun `로그인 — 1회용 번호 재전송 거절 · 5회 잠금 · 없는 ID 도 5회면 막힘 · 문구는 하나`() {
        val b = Browser(port)
        val sealed = b.seal("/api/auth/login", mapOf("password" to USER_PW))
        assertEquals(200, b.post("/api/auth/login", mapOf("loginId" to "staff001", "sealed" to sealed)).status)
        val replayed = { auditRecords().filter { "\"action\":\"LOGIN\"" in it && "\"result\":\"REJECTED_NONCE\"" in it } }
        val before = replayed().size
        assertEquals("NONCE", Browser(port).post("/api/auth/login", mapOf("loginId" to "staff001", "sealed" to sealed)).code())
        // 재전송 거절도 감사 로그에 남는다 — LOGIN · 결과 REJECTED_NONCE(다른 형식 오류와 구분) · 입력한 ID (docs/09. 감사 로그/01. 요구사항.md §2-8)
        val after = replayed()
        assertEquals(before + 1, after.size, after.toString())
        // 봉투는 감사 로그에 내용도 길이도 남기지 않는다 — 성공 · 거절 모두 `<비밀번호>` (docs/09. 감사 로그/01. 요구사항.md §2-4).
        // 성공 기록이 `<비밀번호>` 이면 처리기가 읽은 DTO 가 감사 로그에 넘어간 것이다 (BodyAdvice — §2-9)
        val logins = auditRecords().filter { "\"action\":\"LOGIN\"" in it }
        assertTrue(logins.any { "\"result\":\"SUCCESS\"" in it }, logins.toString())
        logins.forEach { assertTrue("\"sealed\":\"<비밀번호>\"" in it && "\"kem\"" !in it, it) }

        val owner = Browser(port).also { it.login("owner001", USER_PW) }
        val messages = (1..5).map { Browser(port).login("appr0001", "Wrong!2026aa").message() }
        assertEquals(List(4) { "ID 또는 비밀번호가 맞지 않습니다." } + "계정이 잠겼습니다.", messages)
        assertEquals("계정이 잠겼습니다.", Browser(port).login("appr0001", USER_PW).message())
        assertEquals(200, owner.post("/api/users/unlock", mapOf("loginId" to "appr0001")).status)
        assertEquals(200, Browser(port).login("appr0001", USER_PW).status)

        val unknown = (1..6).map { Browser(port).login("nobody01", "Wrong!2026aa").message() }
        assertEquals(List(4) { "ID 또는 비밀번호가 맞지 않습니다." } + listOf("계정이 잠겼습니다.", "계정이 잠겼습니다."), unknown)
        assertEquals(1, owner.post("/api/users/blocked/list").body.size())

        // 잠금 · 해제 기록 — 사유는 request.reason 과 account.lockedReason, 해제는 풀기 전 사유 (docs/09. 감사 로그/02. 레코드.md §2-26 · §2-27)
        val records = auditRecords()
        val lock = records.single { "\"ACCOUNT_LOCK\"" in it && "\"appr0001\"" in it }
        assertTrue("\"reason\":\"FAILED\"" in lock && "\"trigger\":\"LOGIN\"" in lock && "\"lockedReason\":\"FAILED\"" in lock, lock)
        val unlock = records.single { "\"ACCOUNT_UNLOCK\"" in it && "\"appr0001\"" in it }
        assertTrue("\"prevReason\":\"FAILED\"" in unlock && "\"lockedReason\":null" in unlock, unlock)
        val adLock = records.single { "\"ACCOUNT_LOCK\"" in it && "\"nobody01\"" in it }
        assertTrue("\"reason\":\"FAILED\"" in adLock, adLock)

        assertEquals(200, owner.post("/api/users/lock", mapOf("loginId" to "appr0001")).status)
        val admin = auditRecords().single { "\"ACCOUNT_LOCK\"" in it && "\"appr0001\"" in it && "\"ADMIN\"" in it }
        assertTrue("\"reason\":\"ADMIN\"" in admin && "\"lockedReason\":\"ADMIN\"" in admin, admin)
        assertEquals(200, owner.post("/api/users/unlock", mapOf("loginId" to "appr0001")).status)
    }

    private fun auditRecords() =
        jdbc
            .sql("SELECT record FROM bo_audit_outbox UNION ALL SELECT record FROM bo_audit_chain")
            .query(String::class.java)
            .list()
            .filterNotNull()
            .distinct()

    @Test
    @Order(4)
    fun `세션 — 다른 곳 로그인은 이전 세션을 끊고 사유 · IP 를 알린다, 로그아웃은 쿠키를 지운다`() {
        val first = Browser(port).also { it.login("staff001", USER_PW) }
        val second = Browser(port).also { it.login("staff001", USER_PW) }
        val r = first.post("/api/dashboard")
        assertEquals(401, r.status)
        assertEquals("OTHER_LOGIN", r.body["reason"].asString())
        assertEquals("127.0.0.1", r.body["ip"].asString())
        val d = second.post("/api/dashboard")
        assertEquals(200, d.status)
        // 직전 로그인이 같은 IP · 브라우저 · OS 면 평소와 같다 — 로그인 팝업을 띄우지 않는다 (docs/16. 화면.md §2-9)
        assertEquals(0, d.body["common"]["unusual"].size(), d.toString())
        assertEquals(
            "Chrome",
            backoffice.server.access.LoginHistory
                .nameOf("Chrome 157.0.7390.54"),
        )
        assertEquals(
            "Mac OS",
            backoffice.server.access.LoginHistory
                .nameOf("Mac OS 26.1"),
        )
        assertEquals(
            "Windows",
            backoffice.server.access.LoginHistory
                .nameOf("Windows 10_0"),
        )
        assertTrue(d.headers["Session-Expires-In"]!!.single().toLong() in 1700..1800)
        val thing = d.body["menus"].values().first { it["id"].asString() == "thing" }
        assertEquals("[\"delete\",\"list\"]", thing["features"].toString())
        assertEquals("[\"delete\"]", thing["approval"].toString())
        val out = second.post("/api/auth/logout")
        assertEquals(200, out.status)
        assertTrue(out.headers["Clear-Site-Data"]!!.isNotEmpty())
        assertNull(second.cookie)
    }

    @Test
    @Order(5)
    fun `요청 검사 — IP 허용 목록 · 따옴표 없는 숫자 · POST 만`() {
        val b = Browser(port)
        assertEquals(403, b.post("/api/auth/nonce", headers = mapOf("X-Forwarded-For" to "10.9.9.9")).status)
        val n = b.postJson("/api/auth/login", """{"loginId":"staff001","amount":12345678123456789}""")
        assertEquals("NUMBER_NOT_STRING", n.code())
        worker.tick()
        val rec = jdbc.sql("SELECT record FROM bo_audit_chain WHERE result = 'REJECTED_NUMBER_NOT_STRING'").query(String::class.java).single()
        assertTrue("\"amount\":\"12345678123456789\"" in rec, rec)
        // DTO 로 읽기 전에 거절한 요청도 봉투는 `<비밀번호>` 로 (AuditWriter.maskSealed)
        val env = b.seal("/api/auth/login", mapOf("password" to USER_PW))
        val sealedRaw =
            b.postJson(
                "/api/auth/login",
                """{"loginId":"staff001","n":1,"sealed":{"kem":"${env["kem"]}","iv":"${env["iv"]}","data":"${env["data"]}"}}""",
            )
        assertEquals("NUMBER_NOT_STRING", sealedRaw.code())
        worker.tick()
        val masked =
            jdbc
                .sql("SELECT record FROM bo_audit_chain WHERE result = 'REJECTED_NUMBER_NOT_STRING'")
                .query(String::class.java)
                .list()
                .filterNotNull()
                .last()
        assertTrue("\"sealed\":\"<비밀번호>\"" in masked && "\"kem\"" !in masked, masked)
    }

    @Test
    @Order(6)
    fun `개인정보 — 암호화 저장 · 응답 마스킹 · 원문 보기는 결재와 비밀번호 확인 뒤 1회`() {
        val owner = Browser(port).also { it.login("owner001", USER_PW) }
        val created = owner.post("/api/thing/create", mapOf("rrn" to "740421-1234567", "memo" to "메모"))
        assertEquals("740421-1******", created.body["rrn"].asString())
        assertTrue(Regex("THG-U\\d{6}-N000001").matches(created.body["number"].asString()))
        val raw = jdbc.sql("SELECT rrn FROM thing").query(ByteArray::class.java).single()
        assertFalse("740421" in String(raw, Charsets.ISO_8859_1))

        val user = Browser(port).also { it.login("staff001", USER_PW) }
        val query = """{"page":"1"}"""

        fun auth() = user.post("/api/pii/auth", mapOf("api" to "/api/thing/list", "query" to query, "sealed" to user.seal("/api/pii/auth", mapOf("password" to USER_PW))))
        assertEquals("PII_ACCESS_REQUIRED", auth().code())
        // 잠긴 결재자는 목록에 없다 — 요청 값으로 직접 보내도 서버가 DB 값으로 거절한다 (docs/02. API 규칙.md §1-6)
        assertEquals(200, owner.post("/api/users/lock", mapOf("loginId" to "appr0001")).status)
        val lockedApprover = user.post("/api/pii-access/request", mapOf("kind" to "PII_VIEW", "target" to "thing", "approver" to "appr0001"))
        assertEquals(400, lockedApprover.status, lockedApprover.toString())
        assertEquals(200, owner.post("/api/users/unlock", mapOf("loginId" to "appr0001")).status)

        // 요청할 때도 비밀번호를 다시 확인한다 (docs/07. 개인정보 처리.md §4-12-1)
        fun ask(
            kind: String,
            target: String,
            pw: String? = USER_PW,
        ): Map<String, Any> =
            mapOf("kind" to kind, "target" to target, "approver" to "appr0001") +
                (pw?.let { mapOf("sealed" to user.seal("/api/pii-access/request", mapOf("password" to it))) } ?: emptyMap())
        assertEquals(400, user.post("/api/pii-access/request", ask("PII_VIEW", "thing", null)).status, "비밀번호 없이")
        assertEquals("PASSWORD_MISMATCH", user.post("/api/pii-access/request", ask("PII_VIEW", "thing", "Wrong!pass99")).code())
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM bo_access_request").query(Long::class.java).single(), "틀리면 요청이 생기지 않는다")
        val req = user.post("/api/pii-access/request", ask("PII_VIEW", "thing"))
        assertEquals("권한을 요청했습니다. 결재가 끝나면 사용할 수 있습니다.", req.message())
        assertEquals("결재 중인 요청이 있습니다.", user.post("/api/pii-access/request", ask("PII_VIEW", "thing")).message())
        val approver = Browser(port).also { it.login("appr0001", USER_PW) }
        val ad = approver.post("/api/dashboard")
        assertEquals(1, ad.body["pendingApprovals"]?.size(), ad.toString())

        // 승인 · 반려할 때도 결재자 비밀번호를 다시 확인한다 (§4-12-1)
        fun decide(
            path: String,
            id: String,
            pw: String = USER_PW,
        ) = approver.post(path, mapOf("id" to id, "sealed" to approver.seal(path, mapOf("password" to pw))))
        assertEquals(400, approver.post("/api/pii-access/approve", mapOf("id" to req.body["id"].asString())).status, "비밀번호 없이")
        assertEquals("PASSWORD_MISMATCH", decide("/api/pii-access/approve", req.body["id"].asString(), "Wrong!pass99").code())
        assertEquals(200, decide("/api/pii-access/approve", req.body["id"].asString()).status)
        assertEquals(403, approver.post("/api/thing/list", mapOf("page" to "1")).status)

        val token = auth().body["token"].asString()
        val revealed = user.postJson("/api/thing/list", query, mapOf("Pii-Reveal" to token))
        assertEquals("740421-1234567", revealed.body[0]["rrn"].asString())
        assertEquals("no-store", revealed.headers["Cache-Control"]!!.single())
        assertEquals("PII_REVEAL_EXPIRED", user.postJson("/api/thing/list", query, mapOf("Pii-Reveal" to token)).code())
        assertEquals("740421-1******", user.postJson("/api/thing/list", query).body[0]["rrn"].asString())
        // 다른 조회에는 쓸 수 없다 (docs/07. 개인정보 처리.md §4-8)
        val t2 = auth().body["token"].asString()
        assertEquals("PII_REVEAL_EXPIRED", user.postJson("/api/thing/list", """{"page":"2"}""", mapOf("Pii-Reveal" to t2)).code())
        worker.tick()
        val view = jdbc.sql("SELECT record FROM bo_audit_chain WHERE action = 'PII_VIEW' AND result = 'SUCCESS'").query(String::class.java).single()
        assertTrue("\"counts\":{\"주민등록번호\":\"1\"}" in view && "740421-1234567" !in view, view)

        // approval 기능 — 사용자는 결재로 받은 권한이 있어야 (docs/14. 빌더 구조.md §6-6)
        val number = created.body["number"].asString()
        assertEquals("APPROVAL_REQUIRED", user.post("/api/thing/delete", mapOf("number" to number)).code())
        val fr = user.post("/api/pii-access/request", ask("FEATURE", "thing.delete"))
        assertEquals(200, decide("/api/pii-access/approve", fr.body["id"].asString()).status)
        assertEquals(200, user.post("/api/thing/delete", mapOf("number" to number)).status)
    }

    @Test
    @Order(7)
    fun `등급 — 자기보다 낮은 등급만, 등급을 바꾸면 세션을 끊는다`() {
        val owner = Browser(port).also { it.login("owner001", USER_PW) }
        assertEquals(403, owner.post("/api/users/create", mapOf("loginId" to "owner002", "employeeNo" to "E", "name" to "a", "deptCode" to "D", "role" to "OWNER")).status)
        assertEquals(403, owner.post("/api/users/lock", mapOf("loginId" to "chief01")).status)
        val user = Browser(port).also { it.login("staff001", USER_PW) }
        assertEquals(403, user.post("/api/audit/verify").status)
        assertEquals(200, owner.post("/api/users/role", mapOf("loginId" to "staff001", "role" to "AUDITOR")).status)
        val rc = user.post("/api/dashboard")
        assertEquals("ROLE_CHANGED", rc.body["reason"]?.asString(), rc.toString())
        val auditor = Browser(port).also { it.login("staff001", USER_PW) }
        assertEquals(200, auditor.post("/api/audit/list", mapOf("from" to "2026-01-01", "to" to "2099-12-31")).status)
        worker.tick()
        // 대시보드는 한 번만 부른다 — 같은 세션 · 같은 본문을 100ms 안에 다시 보내면 409 DUPLICATE_REQUEST 라 시험이 가끔 깨졌다 (docs/02. API 규칙.md §4-4)
        val dash = owner.post("/api/dashboard")
        assertEquals(200, dash.status, dash.toString())
        val stats = dash.body["loginStats"]
        val periods = (0 until stats.size()).map { stats[it]["period"].asString() }
        assertEquals(listOf("month", "quarter", "year"), periods, stats.toString())
        val week = dash.body["loginWeek"]
        val today = week[week.size() - 1]
        val now = LocalDate.now(ZoneId.of("Asia/Seoul"))
        assertEquals(now.toString(), today["key"].asString(), week.toString())
        val year = dash.body["loginYear"]
        assertEquals(now.monthValue, year.size(), year.toString())
        assertEquals(now.toString().take(7), year[year.size() - 1]["key"].asString(), year.toString())
        assertTrue(year[year.size() - 1]["totalLogins"].asLong() >= today["totalLogins"].asLong(), year.toString())
        assertTrue(today["users"].asLong() >= 2 && today["logins"].asLong() >= today["users"].asLong(), week.toString())
        assertTrue(today["totalUsers"].asLong() >= today["users"].asLong() && today["totalLogins"].asLong() >= today["logins"].asLong(), week.toString())
        assertEquals(0, auditor.post("/api/dashboard").body["loginStats"].size(), "owner 이상만 본다")
        assertEquals(0, auditor.post("/api/dashboard").body["loginWeek"].size(), "owner 이상만 본다")
        assertEquals(0, auditor.post("/api/dashboard").body["loginYear"].size(), "owner 이상만 본다")
        val verified = auditor.post("/api/audit/verify")
        assertEquals(200, verified.status, verified.toString())
        assertTrue(verified.body["ok"].asBoolean(), verified.toString())
        assertEquals(403, auditor.post("/api/thing/list").status)
    }

    @Test
    @Order(9)
    fun `감사 로그 — 체인 검증 · 변조 발견 · 5년 정리 뒤에도 검증 통과`() {
        val tx = TransactionTemplate(txm)
        val old = Instant.now().minus(6 * 366L, ChronoUnit.DAYS)
        tx.executeWithoutResult { writer.write(writer.record("OLD", "system:test", "BATCH", mapOf("n" to "1"), "SUCCESS", occurredAt = old)) }
        worker.tick()
        assertTrue(checks.verify().ok)
        // 정리는 체인 앞에서부터 이어진 옛 줄만 지운다 — 뒤쪽의 옛 줄(OLD) 하나만으로는 지우지 않는다
        assertEquals(0, checks.purge(5))
        // 맨 앞 세 줄을 옛날 줄로 보고 정리한다 (조회용 사본 칸만 바꾼다 — 그 줄들은 지워진다)
        val first = jdbc.sql("SELECT MIN(seq) FROM bo_audit_chain").query(Long::class.java).single()
        jdbc.sql("UPDATE bo_audit_chain SET occurred_at = '2019-01-01T00:00:00.000Z' WHERE seq <= ?").param(first + 2).update()
        assertEquals(3, checks.purge(5))
        assertTrue(checks.verify().ok, "정리 기록의 lastHash 로 남은 첫 줄을 잇는다 (§5-6)")
        // 다음 정리의 기록이 체인에 들어가고 아직 지우지 않은 동안에도 앞선 정리에서 이어진 줄이다 — 몰래 지운 것으로 보지 않는다
        tx.executeWithoutResult { writer.batch("audit-purge", "AUDIT_PURGE", mapOf("lastHash" to "a".repeat(96), "toSeq" to (first + 5).toString())) }
        worker.tick()
        assertTrue(checks.verify().ok)
        // 정리 기록 없이 앞부분을 지우면 몰래 지운 것으로 본다
        val head = jdbc.sql("SELECT MIN(seq) FROM bo_audit_chain").query(Long::class.java).single()
        val saved =
            jdbc
                .sql("SELECT seq, record, prev_hash, hash, occurred_at, actor, action, result, chained_at, kid FROM bo_audit_chain WHERE seq = ?")
                .param(head)
                .query { rs, _ -> (1..10).map { rs.getObject(it) } }
                .single()
        jdbc.sql("DELETE FROM bo_audit_chain WHERE seq = ?").param(head).update()
        assertFalse(checks.verify().ok)
        // 체인 끝 로그의 hash 는 마스킹에 걸리지 않는다 — 가려지면 끝쪽을 지운 것을 로그와 견줄 수 없다 (2026-12-22)
        for (h in listOf("c66216a72f7bbcf1739266841cc97400", "1".repeat(96)).map(backoffice.audit.AuditChainHasher::forLog)) assertEquals(h, backoffice.pii.PiiPatterns.redact(h))
        // 줄 번호를 통째로 옮긴 것도 본다 (2026-12-22)
        jdbc.sql("UPDATE bo_audit_chain SET seq = seq - 1000000").update()
        assertFalse(checks.verify().ok)
        jdbc.sql("UPDATE bo_audit_chain SET seq = seq + 1000000").update()
        jdbc
            .sql(
                "INSERT INTO bo_audit_chain (seq, record, prev_hash, hash, occurred_at, actor, action, result, chained_at, kid) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).params(saved)
            .update()
        assertTrue(checks.verify().ok)

        val seq = jdbc.sql("SELECT seq FROM bo_audit_chain WHERE action = 'OLD'").query(Long::class.java).single()
        jdbc.sql("UPDATE bo_audit_chain SET record = replace(record, 'system:test', 'system:tset') WHERE seq = ?").param(seq).update()
        val bad = checks.verify()
        assertFalse(bad.ok)
        assertEquals(seq, bad.firstBad)
        assertTrue(jdbc.sql("SELECT COUNT(*) FROM bo_alert WHERE code = 'AUDIT_CHAIN_BROKEN'").query(Long::class.java).single() == 1L)
        jdbc.sql("UPDATE bo_audit_chain SET record = replace(record, 'system:tset', 'system:test') WHERE seq = ?").param(seq).update()
        assertTrue(checks.verify().ok)

        // 대기 줄을 고치면 작업기가 멈춘다 (docs/09. 감사 로그/01. 요구사항.md §4-14)
        tx.executeWithoutResult { writer.write(writer.record("X", "system:test", "BATCH", null, "SUCCESS")) }
        jdbc.sql("UPDATE bo_audit_outbox SET record = replace(record, '\"X\"', '\"Y\"')").update()
        worker.tick()
        assertNotNull(worker.stoppedAt())
    }

    @Test
    @Order(50)
    fun `아바타 — 정해진 것만(색 · 동물), primary-owner 전용은 primary-owner 만 고른다`() {
        val po = po()
        assertTrue(
            "po-1" in
                po
                    .post("/api/dashboard")
                    .body["avatars"]
                    .values()
                    .map { it.asString() },
        )
        assertEquals(200, po.post("/api/settings/avatar", mapOf("avatar" to "po-1")).status)
        assertEquals("po-1", po.post("/api/dashboard").body["me"]["avatar"].asString())
        assertEquals(400, po.post("/api/settings/avatar", mapOf("avatar" to "<img>")).status)

        val appr = Browser(port).also { assertEquals(200, it.login("appr0001", USER_PW).status) }
        assertTrue(
            "po-1" !in
                appr
                    .post("/api/dashboard")
                    .body["avatars"]
                    .values()
                    .map { it.asString() },
        )
        assertEquals(403, appr.post("/api/settings/avatar", mapOf("avatar" to "po-2")).status)
        assertEquals(200, appr.post("/api/settings/avatar", mapOf("avatar" to "teal")).status)
        assertEquals("teal", appr.post("/api/dashboard").body["me"]["avatar"].asString())
        assertEquals(200, appr.post("/api/settings/avatar", mapOf("avatar" to "animal-cat")).status)
        assertEquals("animal-cat", appr.post("/api/dashboard").body["me"]["avatar"].asString())
    }

    @Test
    @Order(51)
    fun `SBOM · CBOM — owner 이상만 본다, 파일이 없으면 없다고 알린다`() {
        val po = po()
        val sbom = po.post("/api/boms/sbom")
        assertEquals(200, sbom.status, sbom.toString())
        assertEquals(false, sbom.body["be"]["available"].asBoolean())
        assertEquals(200, po.post("/api/boms/cbom").status)
        val appr = Browser(port).also { assertEquals(200, it.login("appr0001", USER_PW).status) }
        assertEquals(403, appr.post("/api/boms/sbom").status)
        assertEquals(403, appr.post("/api/boms/cbom").status)
    }

    @Test
    @Order(52)
    fun `감사 로그 — 접속 IP · 브라우저 · OS 를 남기고 목록에 보여 준다`() {
        val po = po()
        assertEquals(200, po.post("/api/dashboard").status)
        worker.tick()
        val today =
            java.time.LocalDate
                .now(java.time.ZoneId.of("Asia/Seoul"))
                .toString()
        val r = po.post("/api/audit/list", mapOf("from" to today, "to" to today, "action" to "/api/dashboard"))
        assertEquals(200, r.status, r.toString())
        val row = r.body["page"]["items"][0]
        assertEquals("127.0.0.1", row["ip"].asString(), row.toString())
        assertTrue(row["browser"].asString().isNotBlank() && row["os"].asString().isNotBlank(), row.toString())
        assertTrue("\"client\"" in row["record"].asString())
    }

    @Test
    // 체인 작업기를 멈추는 변조 시험(9번)보다 먼저 — 기록이 체인에 들어가야 목록에 보인다
    @Order(8)
    fun `로그인 기록 — 누가는 접속 IP(다른 계정 세션이 살아 있어도), ID 형식이 아닌 입력은 남기지 않는다`() {
        val po = po()
        // 같은 브라우저(chief01 세션이 살아 있음)에서 ID 칸에 비밀번호 같은 값을 넣고 로그인 실패
        val typo = "Oops!Secret#2026"
        assertEquals(401, po.login(typo, USER_PW).status)
        worker.tick()
        val today =
            java.time.LocalDate
                .now(java.time.ZoneId.of("Asia/Seoul"))
                .toString()
        val r = po.post("/api/audit/list", mapOf("from" to today, "to" to today, "action" to "LOGIN"))
        val items = r.body["page"]["items"]
        val row =
            items.firstOrNull { it["result"].asString() != "SUCCESS" }
                ?: error("실패한 로그인 기록이 없다 — ${items.map { it["seq"].asString() + ":" + it["result"].asString() + ":" + it["target"] }}")
        assertEquals("127.0.0.1", row["actor"].asString(), "세션 계정(chief01)이 아니라 접속 IP — docs/09 레코드 §1-2-1")
        assertEquals(AuthController.NOT_AN_ID, row["target"].asString(), row.toString())
        assertFalse(typo in row["record"].asString(), "ID 칸에 친 값은 감사 기록에 남지 않는다")
    }

    @Test
    @Order(54)
    fun `서버 상태 — 로그인 없이 상태만 돌려준다`() {
        val r = Browser(port).post("/api/health")
        assertEquals(200, r.status)
        assertEquals(1, r.body.size(), "기동 시각 같은 내부 정보는 싣지 않는다 — ${r.body}")
        assertEquals("UP", r.body["status"].asString())
    }

    @Test
    @Order(56)
    fun `접근 IP 관리 — owner 는 보기만, primary-owner 가 더하고 지운다, 스스로 막히게는 지우지 않는다`() {
        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        val ol = owner.post("/api/ip-allow/list")
        assertEquals(200, ol.status, ol.toString())
        assertEquals(false, ol.body["canEdit"].asBoolean())
        assertEquals(listOf("127.0.0.1", "::1"), ol.body["base"].values().map { it["entry"].asString() }, ol.toString())
        assertEquals("127.0.0.1", ol.body["myIp"].asString())
        assertEquals("127.0.0.1", ol.body["myIpAllowedBy"].asString())
        val hq = mapOf("entry" to "10.30.1.*", "memo" to "본사 3층")
        assertEquals(403, owner.post("/api/ip-allow/add", hq).status)

        val po = po()
        // 시험 서버는 127.0.0.1 을 신뢰 프록시로 둔다 — X-Forwarded-For 로 다른 곳에서 온 것처럼 부른다
        val far = mapOf("X-Forwarded-For" to "10.30.1.5")
        assertEquals("IP_DENIED", po.post("/api/ip-allow/list", headers = far).code())
        assertEquals(200, po.post("/api/ip-allow/add", hq).status)
        assertEquals("이미 등록된 IP · 범위입니다.", po.post("/api/ip-allow/add", hq).message())
        assertEquals("이미 기본 허용 IP 에 있는 항목입니다.", po.post("/api/ip-allow/add", mapOf("entry" to "127.0.0.1", "memo" to "x")).message())
        for (bad in listOf("10.*.*.*", "10.0.0.0/8", "example.com")) {
            assertEquals(400, po.post("/api/ip-allow/add", mapOf("entry" to bad, "memo" to "x")).status, bad)
        }
        assertEquals(400, po.post("/api/ip-allow/add", mapOf("entry" to "10.31.0.1", "memo" to " ")).status)
        assertEquals(400, po.post("/api/ip-allow/add", mapOf("entry" to "10.31.0.1", "memo" to "가".repeat(51))).status)

        val pl = po.post("/api/ip-allow/list", headers = far)
        assertEquals(200, pl.status, pl.toString())
        assertEquals(true, pl.body["canEdit"].asBoolean())
        assertEquals("10.30.1.5", pl.body["myIp"].asString())
        assertEquals("10.30.1.*", pl.body["myIpAllowedBy"].asString())
        val row = pl.body["added"].values().singleOrNull() ?: error("추가 목록이 하나가 아니다 — $pl")
        assertEquals(listOf("10.30.1.*", "본사 3층", "chief01"), listOf(row["entry"], row["memo"], row["createdBy"]).map { it.asString() })

        val self = po.post("/api/ip-allow/delete", mapOf("entry" to "10.30.1.*"), far)
        assertEquals(400, self.status, self.toString())
        assertTrue(self.message()!!.startsWith("이 항목을 삭제하시면"), self.toString())
        assertEquals(404, po.post("/api/ip-allow/delete", mapOf("entry" to "10.99.0.0/16")).status)
        assertEquals(200, po.post("/api/ip-allow/delete", mapOf("entry" to "10.30.1.*")).status)
        assertEquals("IP_DENIED", po.post("/api/ip-allow/list", headers = far).code())

        val actions =
            jdbc
                .sql("SELECT record FROM bo_audit_outbox UNION ALL SELECT record FROM bo_audit_chain")
                .query(String::class.java)
                .list()
                .filterNotNull()
                .distinct()
                .filter { "\"IP_ALLOW_" in it && "\"SUCCESS\"" in it && "10.30.1.*" in it }
        assertEquals(2, actions.size, actions.toString())
        assertTrue(actions.any { "본사 3층" in it }, "요청 본문(entry · memo)이 기록에 남는다")
    }

    @Test
    @Order(57)
    fun `화면 IP 확인 — 허용이면 204, 목록 밖이면 403 · IP_DENIED, 판정 근거는 싣지 않는다`() {
        val http =
            java.net.http.HttpClient
                .newHttpClient()

        fun gate(forwarded: String?): java.net.http.HttpResponse<String> {
            val b =
                java.net.http.HttpRequest
                    .newBuilder(java.net.URI.create("http://127.0.0.1:$port/ip-check"))
                    .GET()
            forwarded?.let { b.header("X-Forwarded-For", it) }
            return http.send(
                b.build(),
                java.net.http.HttpResponse.BodyHandlers
                    .ofString(),
            )
        }
        assertEquals(204, gate(null).statusCode())
        val denied = gate("10.40.1.5")
        assertEquals(403, denied.statusCode())
        assertEquals("", denied.body())
        assertEquals("no-store", denied.headers().firstValue("Cache-Control").orElse(null))
        // 화면에서 더한 항목도 같은 판정을 따른다
        val po = po()
        assertEquals(200, po.post("/api/ip-allow/add", mapOf("entry" to "10.40.1.*", "memo" to "화면 확인 시험")).status)
        assertEquals(204, gate("10.40.1.5").statusCode())
        assertEquals(200, po.post("/api/ip-allow/delete", mapOf("entry" to "10.40.1.*")).status)
        assertEquals(403, gate("10.40.1.5").statusCode())
    }

    @Test
    @Order(58)
    fun `도움말 — 로그인한 누구나 기본 정보, 구성 버전 · 등급 안내는 owner 이상만 받는다`() {
        val anon = Browser(port).post("/api/help/info")
        assertEquals(401, anon.status, anon.toString())
        assertEquals("LOGIN_REQUIRED", anon.code())

        val appr = Browser(port).also { assertEquals(200, it.login("appr0001", USER_PW).status) }
        val ar = appr.post("/api/help/info")
        assertEquals(200, ar.status, ar.toString())
        assertTrue(ar.body.has("product") && ar.body.has("version") && ar.body.has("builtAt"), ar.toString())
        assertTrue(ar.body["components"].isNull, "owner 아래 등급에는 구성 버전을 싣지 않는다 — $ar")
        assertTrue(ar.body["roles"].isNull, "owner 아래 등급에는 등급 안내를 싣지 않는다 — $ar")

        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        val or = owner.post("/api/help/info")
        assertEquals(200, or.status, or.toString())
        val rows = or.body["components"].values().associate { it["label"].asString() to it["value"].asString() }
        assertEquals(setOf("공통 라이브러리", "실행 환경", "화면", "데이터 저장소", "비밀번호 해시", "암호 모듈"), rows.keys, or.toString())
        assertTrue(rows.getValue("실행 환경").startsWith("Java ${Runtime.version()}"), or.toString())
        assertTrue(rows.getValue("데이터 저장소").matches(Regex("""SQLite \d+\.\d+.*""")), or.toString())
        assertTrue(rows.getValue("비밀번호 해시").startsWith("Argon2id (spring-security-crypto "), or.toString())
        // 등급 안내 — 다섯 등급 모두, 서버 등급 이름 그대로 (docs/16. 화면.md §1-24-1)
        val roles = or.body["roles"]["entries"].values().map { it["role"].asString() }
        assertEquals(
            backoffice.server.auth.Role.entries
                .map { it.name },
            roles,
            or.toString(),
        )
        // 영문 등급 이름 · 한글 이름 — 화면은 설명 안의 한글 이름에 배경을 칠한다
        val codes = or.body["roles"]["entries"].values().associate { it["code"].asString() to it["name"].asString() }
        assertEquals(
            mapOf("primary-owner" to "최고 관리자", "owner" to "관리자", "approver" to "결재자", "user" to "사용자", "auditor" to "감사인"),
            codes,
            or.toString(),
        )
        or.body["roles"]["entries"].values().forEach { assertTrue(it["summary"].asString().contains(it["name"].asString()), it.toString()) }
    }

    @Test
    @Order(55)
    fun `같은 요청 — 100ms 안에 다시 오면 처음 것만 처리하고 나머지는 409`() {
        val b = Browser(port, spaceRepeats = false)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val calls =
                (1..2).map {
                    pool.submit<Browser.Res> {
                        start.await()
                        b.post("/api/auth/registration/status")
                    }
                }
            start.countDown()
            val res = calls.map { it.get() }
            assertEquals(listOf(200, 409), res.map { it.status }.sorted(), res.toString())
            // 409 는 감사 대기 줄을 넣은 뒤에만 나간다 — 기록하지 못하면 500 (ApiFilter.reject)
            assertEquals("DUPLICATE_REQUEST", res.single { it.status == 409 }.code())
        } finally {
            pool.shutdown()
        }
        Thread.sleep(150)
        assertEquals(200, b.post("/api/auth/registration/status").status, "100ms 가 지나면 다시 받는다")
        // 다른 본문은 같은 요청이 아니다
        assertEquals(200, b.post("/api/auth/registration/status", mapOf("x" to "1")).status)
    }

    @Test
    @Order(59)
    fun `페퍼 kid — 접두어 없는 옛 값으로 로그인하면 활성 페퍼로 다시 해시된다`() {
        val legacy = hasherOf(keyDir.resolve("password-pepper-hmac-sha384.key"), 1).hash(USER_PW).removePrefix("{p1}")
        accounts.insert("pep00001", legacy, Role.USER, "E-pep1", "김연화", "D1", "t", null)
        assertEquals(1, PasswordHasher.pepperKid(hashOf("pep00001")))
        assertEquals(200, Browser(port).login("pep00001", USER_PW).status)
        val after = hashOf("pep00001")
        assertTrue(after.startsWith("{p2}\$argon2id\$"), after)
        assertEquals(200, Browser(port).login("pep00001", USER_PW).status, "다시 해시한 값으로도 로그인된다")
        assertEquals(after, hashOf("pep00001"), "활성 페퍼 값은 다시 해시하지 않는다")
        // 새로 만든 계정도 활성 kid
        assertTrue(hashOf("chief01").startsWith("{p2}"), hashOf("chief01"))
    }

    @Test
    @Order(60)
    fun `페퍼 kid — 설정에 없는 kid 의 계정은 비밀번호 틀림과 같은 응답으로 거절, 다른 계정은 정상, 초기화하면 복구된다`() {
        val dir3 = Files.createTempDirectory("bo-pep3")
        val gone = hasherOf(TestKeyFiles.secret(dir3, "password-pepper-hmac-sha384-kid3.key", KeyFiles.Purpose.PASSWORD_PEPPER, 3), 3).hash(USER_PW)
        accounts.insert("pep00003", gone, Role.USER, "E-pep3", "김연화", "D1", "t", null)

        val right = Browser(port).login("pep00003", USER_PW)
        val wrong = Browser(port).login("pep00001", "Wrong!2026aa")
        assertEquals(wrong.status, right.status, right.toString())
        assertEquals(wrong.code(), right.code(), right.toString())
        assertEquals(wrong.message(), right.message(), "계정 상태가 응답 문구로 드러나지 않는다")
        assertEquals(
            1,
            jdbc.sql("SELECT failed_count FROM bo_account WHERE login_id = 'pep00003'").query(Int::class.java).single(),
            "비밀번호 틀림과 같게 센다 — 5회면 잠김 문구로 바뀌는 것까지 같게",
        )
        assertEquals(200, Browser(port).login("pep00001", USER_PW).status, "다른 계정은 그대로 로그인된다")
        assertTrue("kid 3: 1 [설정에 없음" in auth.pepperCensus(), auth.pepperCensus())

        // 로그인된 세션의 저장값이 설정 밖 페퍼가 되면 — 로그인한 뒤라 안내 문구를 낸다. 실패 횟수에는 더하지 않는다
        val b = Browser(port).also { assertEquals(200, it.login("pep00001", USER_PW).status) }
        val before = jdbc.sql("SELECT failed_count FROM bo_account WHERE login_id = 'pep00001'").query(Int::class.java).single()
        val saved = hashOf("pep00001")
        accounts.updateHash("pep00001", gone)
        val ch = changePw(b, USER_PW, "NewPass!2026b")
        assertEquals("PASSWORD_RESET_REQUIRED", ch.code(), ch.toString())
        assertEquals("비밀번호를 확인할 수 없습니다. 관리자에게 비밀번호 초기화를 요청하세요.", ch.message())
        assertEquals(before, jdbc.sql("SELECT failed_count FROM bo_account WHERE login_id = 'pep00001'").query(Int::class.java).single())
        accounts.updateHash("pep00001", saved)

        // 관리자 초기화 — 임시 비밀번호는 활성 페퍼로 만든다
        val r = po().post("/api/users/reset-password", mapOf("loginId" to "pep00003"))
        assertEquals(200, r.status, r.toString())
        assertTrue(hashOf("pep00003").startsWith("{p2}"), hashOf("pep00003"))
        assertEquals(200, Browser(port).login("pep00003", r.body["tempPassword"].asString()).status)
    }

    @Test
    @Order(61)
    fun `페퍼 kid — 예전 페퍼로 만든 이력도 재사용 검사에 걸린다`() {
        val old = hasherOf(keyDir.resolve("password-pepper-hmac-sha384.key"), 1).hash("Older!2026ab")
        jdbc.sql("UPDATE bo_account SET previous_hash_1 = ? WHERE login_id = 'pep00001'").param(old).update()
        val b = Browser(port).also { assertEquals(200, it.login("pep00001", USER_PW).status) }
        assertEquals("최근에 쓴 비밀번호는 다시 쓸 수 없습니다.", changePw(b, USER_PW, "Older!2026ab").message())
        val ok = changePw(b, USER_PW, "Newer!2026ab")
        assertEquals(200, ok.status, ok.toString())
        assertTrue(hashOf("pep00001").startsWith("{p2}"), hashOf("pep00001"))
    }

    @Test
    @Order(62)
    fun `차단 IP 관리 — owner 는 보기만, primary-owner 가 막고 푼다, 자기 IP 는 막지 않는다`() {
        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        assertEquals(200, owner.post("/api/ip-block/list").status)
        assertEquals(403, owner.post("/api/ip-block/add", mapOf("entry" to "10.70.0.1", "memo" to "시험")).status)

        val po = po()
        val self = po.post("/api/ip-block/add", mapOf("entry" to "127.0.0.1", "memo" to "시험"))
        assertEquals("지금 접속하신 IP 가 포함되어 차단하지 않았습니다.", self.message(), self.toString())
        assertEquals(200, po.post("/api/ip-block/add", mapOf("entry" to "10.70.0.1", "memo" to "장난 공격")).status)
        assertEquals("이미 차단된 IP · 범위입니다.", po.post("/api/ip-block/add", mapOf("entry" to "10.70.0.1", "memo" to "다시")).message())
        val rows = po.post("/api/ip-block/list").body["rows"]
        assertEquals(listOf("10.70.0.1", "ADMIN", "장난 공격", "chief01"), listOf("entry", "reason", "detail", "createdBy").map { rows[0][it].asString() })
        assertEquals(200, po.post("/api/ip-block/delete", mapOf("entry" to "10.70.0.1")).status)
        val after = po.post("/api/ip-block/list")
        assertEquals(0, after.body["rows"].size(), after.toString())

        val records = auditRecords().filter { "\"IP_BLOCK\"" in it || "\"IP_UNBLOCK\"" in it }.filter { "\"SUCCESS\"" in it && "10.70.0.1" in it }
        assertEquals(2, records.size, records.toString())
        assertTrue(records.any { "\"IP_BLOCK\"" in it && "\"reason\":\"ADMIN\"" in it && "장난 공격" in it }, records.toString())
        assertTrue(records.any { "\"IP_UNBLOCK\"" in it && "\"prevReason\":\"ADMIN\"" in it }, records.toString())
    }

    @Test
    // 체인 작업기를 멈추는 변조 시험(9번)보다 먼저 — 목록은 체인에 들어간 로그인 기록을 읽는다
    @Order(8)
    fun `디바이스 관리 — 내 로그인 IP 만 차단 요청, 바로 막고 owner 가 승인 · 반려, 자기 요청은 자기가 못 본다`() {
        val po = po()
        assertEquals(200, po.post("/api/ip-allow/add", mapOf("entry" to "10.40.0.*", "memo" to "시험")).status)

        // 10.40.0.x 에서 로그인한 뒤 여기(127.0.0.1)서 다시 로그인한다 — 앞 세션은 끊긴다
        fun loginFrom(
            id: String,
            ip: String,
        ) = Browser(port).let { b ->
            assertEquals(
                200,
                b.post("/api/auth/login", mapOf("loginId" to id, "sealed" to b.seal("/api/auth/login", mapOf("password" to USER_PW))), mapOf("X-Forwarded-For" to ip)).status,
            )
        }
        loginFrom("appr0001", "10.40.0.7")
        loginFrom("owner001", "10.40.0.8")
        val appr = Browser(port).also { assertEquals(200, it.login("appr0001", USER_PW).status) }
        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        worker.tick()

        val list = appr.post("/api/me/devices")
        assertEquals(200, list.status, list.toString())
        val ips = (0 until list.body["devices"].size()).map { list.body["devices"][it]["ip"].asString() }
        assertTrue("10.40.0.7" in ips && "127.0.0.1" in ips, list.toString())

        fun ask(
            b: Browser,
            ip: String,
        ) = b.post("/api/me/devices/block", mapOf("ip" to ip, "reason" to "내가 아닌 접속"))
        assertEquals(400, ask(appr, "10.40.0.8").status, "남의 로그인 IP 는 안 된다")
        assertEquals(400, ask(appr, "127.0.0.1").status, "지금 IP 는 안 된다")
        assertEquals(400, ask(appr, "10.40.0.0/24").status, "범위는 안 된다")
        assertEquals(200, ask(appr, "10.40.0.7").status)
        assertEquals("이미 차단된 IP 입니다.", ask(appr, "10.40.0.7").message())
        assertEquals("USER_REQUEST", jdbc.sql("SELECT reason FROM bo_ip_block WHERE entry = '10.40.0.7'").query(String::class.java).single())
        val mine = appr.post("/api/me/devices").body["devices"]
        val row = (0 until mine.size()).map { mine[it] }.single { it["ip"].asString() == "10.40.0.7" }
        assertEquals("PENDING", row["block"].asString(), mine.toString())
        assertEquals(200, ask(owner, "10.40.0.8").status)

        // 확인은 owner 이상 — 자기 요청은 못 한다
        val reqs = owner.post("/api/ip-block/requests").body

        fun idOf(ip: String) = (0 until reqs.size()).map { reqs[it] }.single { it["ip"].asString() == ip }["id"].asString()
        assertEquals(403, appr.post("/api/ip-block/requests/approve", mapOf("id" to idOf("10.40.0.7"))).status)
        assertEquals(403, owner.post("/api/ip-block/requests/approve", mapOf("id" to idOf("10.40.0.8"))).status)
        assertEquals(200, owner.post("/api/ip-block/requests/reject", mapOf("id" to idOf("10.40.0.7"))).status)
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM bo_ip_block WHERE entry = '10.40.0.7'").query(Long::class.java).single(), "반려하면 다시 연다")
        assertEquals(404, owner.post("/api/ip-block/requests/reject", mapOf("id" to idOf("10.40.0.7"))).status, "이미 확인한 요청")
        assertEquals(200, po.post("/api/ip-block/requests/approve", mapOf("id" to idOf("10.40.0.8"))).status)
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM bo_ip_block WHERE entry = '10.40.0.8'").query(Long::class.java).single(), "승인하면 그대로 둔다")
        val ownerRow = owner.post("/api/me/devices").body["devices"].let { d -> (0 until d.size()).map { d[it] }.single { it["ip"].asString() == "10.40.0.8" } }
        assertEquals("APPROVED", ownerRow["block"].asString())

        worker.tick()
        val records = auditRecords().filter { "\"SUCCESS\"" in it }
        listOf("IP_BLOCK_REQUEST", "IP_BLOCK_APPROVE", "IP_BLOCK_REJECT").forEach { a -> assertTrue(records.any { "\"$a\"" in it }, a) }

        // 설정 > IP 위치 DB — owner 이상만. 시험 서버에는 위치 DB 가 없다
        assertEquals(403, appr.post("/api/ip-geo/info").status)
        val geo = owner.post("/api/ip-geo/info")
        assertEquals(false, geo.body["exists"].asBoolean(), geo.toString())
        assertTrue(owner.post("/api/ip-geo/ranges", mapOf("from" to "8.8.8.8", "size" to "10")).body["hit"].isNull)
        assertEquals(0, owner.post("/api/ip-geo/ranges", mapOf("from" to "", "size" to "10")).body["rows"].size())
        assertEquals(400, owner.post("/api/ip-geo/ranges", mapOf("from" to "", "size" to "7")).status)

        // 업로드로 넣기 — primary-owner 만, 조각으로 받아 뒤에서 넣는다 (docs/06. 사용자 관리.md §4-7-1)
        val name = "dbip-city-lite-2026-11.csv.gz"

        fun gz(text: String) =
            java.io
                .ByteArrayOutputStream()
                .also { o ->
                    java.util.zip
                        .GZIPOutputStream(o)
                        .use { it.write(text.toByteArray()) }
                }.toByteArray()

        fun load(
            csv: String,
            mode: String,
        ): String {
            val bytes = gz(csv)
            val begin = po.post("/api/ip-geo/load/begin", mapOf("name" to name, "size" to bytes.size.toString()))
            val id = begin.body["id"]?.asString() ?: error("넣기 시작 실패 — $begin")
            assertEquals(200, po.upload("/api/ip-geo/load/chunk", mapOf("id" to id, "index" to "0"), "part", bytes).status)
            assertEquals(200, po.post("/api/ip-geo/load/finish", mapOf("id" to id, "mode" to mode)).status)
            // 상태 확인 간격은 중복 요청 창(100ms, docs/02. API 규칙.md §4-4)보다 길게 — 50ms 로 물으면 두 번째 물음이 409 로 거절돼
            // 시험이 중간에 멈추고, 넣어 둔 차단 · 허용 항목이 남아 뒤의 IP 시험까지 깨졌다. 바쁜 PC 에서도 끝나게 30초까지 기다린다
            repeat(200) {
                val r = po.post("/api/ip-geo/load/status")
                assertEquals(200, r.status, r.toString())
                val state = r.body["state"].asString()
                if (state != "LOADING" && state != "UPLOADING") return state + "|" + r.body["message"].asString()
                Thread.sleep(150)
            }
            error("넣기가 30초 안에 끝나지 않았다")
        }
        assertEquals(403, owner.post("/api/ip-geo/load/begin", mapOf("name" to name, "size" to "10")).status)
        assertEquals(400, po.post("/api/ip-geo/load/begin", mapOf("name" to "evil.sh", "size" to "10")).status)
        val city = "1.0.0.0,1.0.0.255,OC,AU,Queensland,\"South Brisbane\",-27.4,153.0\n1.0.1.0,1.0.3.255,AS,CN,Fujian,Fuzhou,26,119\n"
        assertTrue(load(city, "new").startsWith("DONE"))

        fun hitOf(ip: String) =
            owner.post("/api/ip-geo/ranges", mapOf("from" to ip, "size" to "10")).body.let { b ->
                (0 until b["rows"].size()).map { b["rows"][it] }.single {
                    it["start"].asString() ==
                        b["hit"].asString()
                }
            }
        assertEquals("South Brisbane", hitOf("1.0.0.7")["city"].asString())
        // UPDATE — 겹친 부분만 바꾸고 앞뒤는 남긴다
        assertTrue(load("1.0.2.0,1.0.2.127,AS,KR,Seoul,Seoul,37,127\n", "update").startsWith("DONE"))
        val after = owner.post("/api/ip-geo/ranges", mapOf("from" to "", "size" to "10")).body["rows"]
        assertEquals(listOf("1.0.0.0", "1.0.1.0", "1.0.2.0", "1.0.2.128"), (0 until after.size()).map { after[it]["start"].asString() }, after.toString())
        assertEquals("CN", hitOf("1.0.3.1")["country"].asString())
        assertEquals("1.0.2.128", owner.post("/api/ip-geo/ranges", mapOf("from" to "1.0.3.1", "size" to "10")).body["rows"][0]["start"].asString(), "든 구간부터")
        // 틀린 형식은 실패하고 DB 는 그대로
        assertTrue(load("1.0.0.0,1.0.0.255\n", "new").startsWith("FAILED"))
        assertEquals("KR", hitOf("1.0.2.5")["country"].asString())
        assertEquals("KR", hitOf(" 1.0.2.5. ")["country"].asString(), "끝의 점 · 공백은 뗀다")

        // 나라 · 지역 · 도시 검색
        fun startsOf(body: Map<String, String>) =
            owner.post("/api/ip-geo/ranges", body + mapOf("size" to "10")).body["rows"].let { r -> (0 until r.size()).map { r[it]["start"].asString() } }
        assertEquals(listOf("1.0.1.0", "1.0.2.128"), startsOf(mapOf("country" to "cn")))
        assertEquals(listOf("1.0.0.0"), startsOf(mapOf("country" to "AU", "region" to "Queensland", "city" to "brisbane")))
        assertEquals(400, owner.post("/api/ip-geo/ranges", mapOf("region" to "Seoul", "size" to "10")).status, "지역은 나라를 고른 뒤")
        assertEquals(listOf("AU", "CN", "KR"), owner.post("/api/ip-geo/options", mapOf("country" to "")).body.let { b -> (0 until b.size()).map { b[it].asString() } })
        assertEquals(listOf("Fujian"), owner.post("/api/ip-geo/options", mapOf("country" to "CN")).body.let { b -> (0 until b.size()).map { b[it].asString() } })
        assertTrue(owner.post("/api/ip-geo/info").body["meta"]["imported_by"].asString() == "chief01")

        // 뒷정리 — 다른 시험에 남기지 않는다
        assertEquals(200, po.post("/api/ip-block/delete", mapOf("entry" to "10.40.0.8")).status)
        assertEquals(200, po.post("/api/ip-allow/delete", mapOf("entry" to "10.40.0.*")).status)
    }

    @Test
    // 체인 작업기를 멈추는 변조 시험(9번)보다 먼저 — 위 디바이스 관리 시험과 같다
    @Order(8)
    fun `디바이스 관리 — 여럿이 함께 쓰는 IP(다른 계정도 로그인한 IP · 화면 서버 주소)는 다른 곳에서 요청해도 막지 않는다`() {
        val po = po()
        assertEquals(200, po.post("/api/ip-allow/add", mapOf("entry" to "10.41.0.*", "memo" to "시험")).status)

        fun loginFrom(
            id: String,
            ip: String,
        ) = Browser(port).also { b ->
            val r = b.post("/api/auth/login", mapOf("loginId" to id, "sealed" to b.seal("/api/auth/login", mapOf("password" to USER_PW))), mapOf("X-Forwarded-For" to ip))
            assertEquals(200, r.status, r.toString())
        }
        // 공용 출구(NAT · VDI) 10.41.0.5 — 두 계정이 그 주소로 로그인했다. 10.41.0.6 은 staff001 만 썼다
        loginFrom("staff001", "10.41.0.5")
        loginFrom("appr0001", "10.41.0.5")
        loginFrom("staff001", "10.41.0.6")
        // staff001 은 지금 다른 허용 주소(10.41.0.9)에서 요청한다 — 지금 IP 검사로는 걸리지 않는다
        val far = mapOf("X-Forwarded-For" to "10.41.0.9")
        val staff = loginFrom("staff001", "10.41.0.9")
        worker.tick()

        fun ask(ip: String) = staff.post("/api/me/devices/block", mapOf("ip" to ip, "reason" to "내가 아닌 접속"), far)

        fun blocked(ip: String) =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_ip_block WHERE entry = ?")
                .param(ip)
                .query(Long::class.java)
                .single()

        fun requested(ip: String) =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_ip_block_request WHERE ip = ?")
                .param(ip)
                .query(Long::class.java)
                .single()
        val sharedMsg = "여러 사용자가 함께 쓰는 IP 는 차단을 요청할 수 없습니다. 관리자에게 문의하세요."

        val nat = ask("10.41.0.5")
        assertEquals(400, nat.status, nat.toString())
        assertEquals(sharedMsg, nat.message())
        assertEquals(0, blocked("10.41.0.5"), "공용 출구를 막으면 그 뒤의 모두가 막힌다")
        assertEquals(0, requested("10.41.0.5"))
        // 화면 서버 · 신뢰 프록시 주소(127.0.0.1) — staff001 의 로그인 기록에 있어도 받지 않는다
        val front = ask("127.0.0.1")
        assertEquals(400, front.status, front.toString())
        assertEquals(sharedMsg, front.message())
        assertEquals(0, blocked("127.0.0.1"))
        // 대조군 — 나만 쓴 IP 는 전과 같이 바로 막는다
        assertEquals(200, ask("10.41.0.6").status)
        assertEquals(1, blocked("10.41.0.6"))

        // 뒷정리 — 다른 시험에 남기지 않는다
        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        val reqs = owner.post("/api/ip-block/requests").body
        val id = (0 until reqs.size()).map { reqs[it] }.single { it["ip"].asString() == "10.41.0.6" }["id"].asString()
        assertEquals(200, owner.post("/api/ip-block/requests/reject", mapOf("id" to id)).status)
        assertEquals(0, blocked("10.41.0.6"))
        assertEquals(200, po.post("/api/ip-allow/delete", mapOf("entry" to "10.41.0.*")).status)
    }

    @Test
    @Order(70)
    fun `가입 요청 — 로그인 없이 요청, 결과 문구는 하나, primary-owner 만 승인 · 반려, 승인하면 임시 비밀번호로 로그인`() {
        val guest = Browser(port)
        val ask = { id: String -> guest.signup(mapOf("loginId" to id, "employeeNo" to "S-$id", "name" to "박가입", "deptCode" to "D1", "reason" to "업무 배정")) }
        // 처음에는 꺼져 있다 — 로그인 화면에 버튼이 없고 요청도 받지 않는다 (docs/16. 화면.md §1-38)
        assertNull(guest.post("/api/health").body["signup"])
        assertEquals("SIGNUP_CLOSED", ask("joiner01").code())
        // 시스템 설정은 primary-owner 만 — owner 는 볼 수도 바꿀 수도 없다
        val ownerB = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        assertEquals(403, ownerB.post("/api/system-settings").status)
        assertEquals(403, ownerB.post("/api/system-settings/save", mapOf("name" to "signup", "enabled" to true)).status)
        val chief = po()
        // 해외 IP 차단 — IP 위치 DB 가 없으면 켤 수 없다. 있으면 켜고(127.0.0.1 은 나라를 몰라 막히지 않는다) 다시 끈다
        val geoReady = chief.post("/api/system-settings").body["geoReady"].asBoolean()
        assertEquals(if (geoReady) 200 else 400, chief.post("/api/system-settings/save", mapOf("name" to "foreign-block", "enabled" to true)).status)
        assertEquals(200, chief.post("/api/system-settings/save", mapOf("name" to "foreign-block", "enabled" to false)).status)
        val on = chief.post("/api/system-settings/save", mapOf("name" to "signup", "enabled" to true))
        assertEquals(200, on.status, on.toString())
        assertTrue(on.body["items"].single { it["name"].asString() == "signup" }["enabled"].asBoolean())
        assertEquals(true, guest.post("/api/health").body["signup"].asBoolean())
        val first = ask("joiner01")
        assertEquals(200, first.status, first.toString())
        // 같은 ID 를 다시 보내도 · 이미 있는 계정이어도 문구가 같고 똑같이 쌓인다 — 대기 수로 ID 가 있는지 알 수 없게 (docs/06. 사용자 관리.md §5-2)
        assertEquals(first.message(), ask("joiner01").message())
        assertEquals(first.message(), ask("staff001").message())
        val pending = { id: String ->
            jdbc
                .sql("SELECT COUNT(*) FROM bo_signup_request WHERE login_id = ? AND status = 'PENDING'")
                .param(id)
                .query(Long::class.java)
                .single()
        }
        assertEquals(2L, pending("joiner01"))
        assertEquals(1L, pending("staff001"))
        // 봉투 없이 평문으로 보낸 옛 형식은 받지 않는다 · 다른 API 용 봉투도 열리지 않는다 (docs/06. 사용자 관리.md §5-8)
        val fields = mapOf("employeeNo" to "S-j2", "name" to "박가입", "deptCode" to "D1", "reason" to "업무 배정")
        val plain = guest.post("/api/auth/signup", fields + ("loginId" to "joiner02"))
        assertEquals(400, plain.status, plain.toString())
        val moved = guest.post("/api/auth/signup", mapOf("loginId" to "joiner02", "sealed" to guest.seal("/api/auth/login", fields)))
        assertEquals("ENVELOPE", moved.code(), moved.toString())
        assertEquals(0L, pending("joiner02"))
        // 형식이 틀리면 알린다 — ID 가 있는지와는 상관없다
        assertEquals("ID 는 영문 · 숫자 5 ~ 20자입니다.", ask("a!").message())

        // owner 는 볼 수도 승인할 수도 없다
        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        assertEquals(403, owner.post("/api/signup/requests").status)

        val po = po()
        val list = po.post("/api/signup/requests")
        assertEquals(200, list.status, list.toString())
        val row = list.body.first { it["loginId"].asString() == "joiner01" && it["status"].asString() == "PENDING" }
        assertEquals("박*입", row["name"].asString())
        val id = row["id"].asString()

        // 비밀번호가 틀리면 승인하지 않는다
        val wrong =
            po.post(
                "/api/signup/requests/approve",
                mapOf(
                    "id" to id,
                    "role" to "USER",
                    "sealed" to po.seal("/api/signup/requests/approve", mapOf("password" to "Wrong!2026zz")),
                ),
            )
        assertEquals("PASSWORD_MISMATCH", wrong.code(), wrong.toString())
        assertNull(accounts.find("joiner01"))
        // primary-owner 등급은 줄 수 없다
        val top =
            po.post(
                "/api/signup/requests/approve",
                mapOf(
                    "id" to id,
                    "role" to "PRIMARY_OWNER",
                    "sealed" to po.seal("/api/signup/requests/approve", mapOf("password" to PO_PW)),
                ),
            )
        assertEquals(400, top.status, top.toString())

        val ok = po.post("/api/signup/requests/approve", mapOf("id" to id, "role" to "APPROVER", "sealed" to po.seal("/api/signup/requests/approve", mapOf("password" to PO_PW))))
        assertEquals(200, ok.status, ok.toString())
        val temp = ok.body["tempPassword"].asString()
        assertEquals(Role.APPROVER, accounts.find("joiner01")!!.role)
        // 같은 ID 로 겹쳐 보낸 다른 요청은 남는다 — 이제 있는 ID 라 승인에서 막히고 반려한다
        assertEquals(1L, pending("joiner01"))
        // 임시 비밀번호로 로그인하면 비밀번호부터 바꿔야 한다
        val joiner = Browser(port)
        val login = joiner.login("joiner01", temp)
        assertEquals(200, login.status, login.toString())
        assertTrue(login.body["mustChangePassword"].asBoolean(), login.toString())

        // 반려 — 사유가 있어야 하고 기록에 남는다
        ask("joiner02")
        val id2 =
            po
                .post("/api/signup/requests")
                .body
                .single { it["loginId"].asString() == "joiner02" && it["status"].asString() == "PENDING" }["id"]
                .asString()
        val noReason = po.post("/api/signup/requests/reject", mapOf("id" to id2, "reason" to " ", "sealed" to po.seal("/api/signup/requests/reject", mapOf("password" to PO_PW))))
        assertEquals(400, noReason.status)
        val rejected =
            po.post(
                "/api/signup/requests/reject",
                mapOf(
                    "id" to id2,
                    "reason" to "소속 확인 안 됨",
                    "sealed" to po.seal("/api/signup/requests/reject", mapOf("password" to PO_PW)),
                ),
            )
        assertEquals(200, rejected.status, rejected.toString())
        assertNull(accounts.find("joiner02"))
        assertEquals(
            "소속 확인 안 됨",
            jdbc
                .sql("SELECT reject_reason FROM bo_signup_request WHERE id = ?")
                .param(id2.toLong())
                .query(String::class.java)
                .single(),
        )

        // 7일 지난 대기는 만료된다
        ask("joiner03")
        jdbc.sql("UPDATE bo_signup_request SET requested_at = ${backoffice.server.db.DbTime.minusDays(8)} WHERE login_id = 'joiner03'").update()
        val expired = po.post("/api/signup/requests").body.single { it["loginId"].asString() == "joiner03" }
        assertEquals("EXPIRED", expired["status"].asString())
        // 다시 끈다 — 다른 시험에 남기지 않는다
        assertEquals(200, po.post("/api/system-settings/save", mapOf("name" to "signup", "enabled" to false)).status)
        assertEquals("SIGNUP_CLOSED", ask("joiner04").code())
    }

    @Test
    @Order(80)
    fun `계정 정책 — primary-owner 만 바꾸고, 범위 · 관계를 서버가 판정하고, 바꾼 값이 판정에 바로 쓰인다`() {
        val defaults = mapOf("password-max-days" to "90", "password-warn-days" to "7", "dormant-warn-days" to "30", "dormant-lock-days" to "90")
        val save = { b: Browser, v: Map<String, String> -> b.post("/api/system-settings/account-policy", mapOf("values" to v)) }
        val ownerB = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        assertEquals(403, save(ownerB, defaults).status)
        val chief = po()
        // 처음에는 코드 기본값 (docs/04. 비밀번호.md §3 · docs/06. 사용자 관리.md §2-1)
        val view = chief.post("/api/system-settings").body["accountPolicy"]["items"]
        assertEquals(defaults, view.associate { it["name"].asString() to it["value"].asLong().toString() })
        // 범위 밖 · 관계가 어긋난 값은 400 (사용자 결정 2026-12-03: 상한 365일, 자동 잠금 하한 30일)
        for (bad in listOf(
            defaults + ("password-max-days" to "366"),
            defaults + ("password-max-days" to "0"),
            defaults + ("dormant-lock-days" to "29"),
            defaults + ("password-warn-days" to "90"),
            defaults + ("dormant-warn-days" to "90"),
            defaults + ("dormant-lock-days" to "abc"),
            defaults - "dormant-lock-days",
        )) {
            assertEquals(400, save(chief, bad).status, bad.toString())
        }
        // 비밀번호를 바꾼 지 10일 — 주기를 10일로 줄이면 비밀번호 변경만 쓸 수 있다
        jdbc.sql("UPDATE bo_account SET password_changed_at = ${backoffice.server.db.DbTime.minusDays(10)} WHERE login_id = 'staff001'").update()
        val staff = Browser(port).also { assertEquals(200, it.login("staff001", USER_PW).status) }
        assertEquals(false, staff.post("/api/dashboard").body["me"]["mustChangePassword"].asBoolean())
        val tight = save(chief, defaults + ("password-max-days" to "10") + ("password-warn-days" to "3"))
        assertEquals(200, tight.status, tight.toString())
        assertEquals(10L, tight.body["accountPolicy"]["items"].single { it["name"].asString() == "password-max-days" }["value"].asLong())
        assertEquals("PASSWORD_CHANGE_REQUIRED", staff.post("/api/thing/list").code())
        // 되돌린다 — 다른 시험에 남기지 않는다
        assertEquals(200, save(chief, defaults).status)
        jdbc.sql("UPDATE bo_account SET password_changed_at = ${backoffice.server.db.DbTime.NOW} WHERE login_id = 'staff001'").update()
        assertEquals(false, staff.post("/api/dashboard").body["me"]["mustChangePassword"].asBoolean())
    }

    @Test
    @Order(81)
    fun `장기 미사용 — 로그인 시도에서 비밀번호 확인 전에 잠그고, 잠금 해제하면 그때부터 다시 센다`() {
        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }

        fun idle(id: String) =
            jdbc
                .sql(
                    "UPDATE bo_account SET login_at = ${backoffice.server.db.DbTime.minusDays(100)}, " +
                        "created_at = ${backoffice.server.db.DbTime.minusDays(200)}, idle_reset_at = NULL WHERE login_id = ?",
                ).param(id)
                .update()

        fun reason(id: String) =
            jdbc
                .sql("SELECT locked_reason FROM bo_account WHERE login_id = ?")
                .param(id)
                .query(String::class.java)
                .optional()
                .orElse(null)

        fun dormantLocks(id: String) = auditRecords().filter { "\"action\":\"ACCOUNT_LOCK\"" in it && "\"loginId\":\"$id\"" in it && "\"DORMANT\"" in it }

        // 1) 로그인 시도 — 배치 전이어도 잠근다. 비밀번호가 틀려도 같은 응답(장기 미사용인지 드러내지 않는다)
        idle("staff001")
        assertEquals("ACCOUNT_LOCKED", Browser(port).login("staff001", "Wrong!pass99").code())
        assertEquals("DORMANT", reason("staff001"))
        worker.tick()
        val atLogin = dormantLocks("staff001").single()
        assertTrue("\"actor\":\"system:account-dormant-lock\"" in atLogin && "\"trigger\":\"LOGIN\"" in atLogin && "\"since\":\"" in atLogin, atLogin)

        // 2) 잠금 해제하면 그때부터 다시 센다 — 다음 배치가 다시 잠그지 않는다
        assertEquals(200, owner.post("/api/users/unlock", mapOf("loginId" to "staff001")).status)
        batches.dormantLock()
        assertNull(reason("staff001"))
        assertEquals(200, Browser(port).login("staff001", USER_PW).status)

        // 3) 배치 — 기준 시각(since)을 함께 남긴다
        idle("appr0001")
        batches.dormantLock()
        assertEquals("DORMANT", reason("appr0001"))
        worker.tick()
        val byBatch = dormantLocks("appr0001").last()
        assertTrue("\"actor\":\"system:account-dormant-lock\"" in byBatch && "\"since\":\"" in byBatch, byBatch)
        assertEquals(200, owner.post("/api/users/unlock", mapOf("loginId" to "appr0001")).status)
        batches.dormantLock()
        assertNull(reason("appr0001"))
    }

    @Test
    @Order(82)
    fun `평소와 다른 로그인 — 직전 로그인의 브라우저 · OS 가 최근 90일에 없으면 알리고, 버전만 다르면 알리지 않는다`() {
        val firefox = "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0"
        val firefoxNewer = "Mozilla/5.0 (X11; Linux x86_64; rv:141.0) Gecko/20100101 Firefox/141.0"

        fun loginWith(ua: String?) =
            Browser(port).also { b ->
                // 같은 ID 의 로그인이 100ms 안에 이어지면 같은 요청으로 거절된다(docs/02. API 규칙.md §4-4) — 그 사이를 둔다
                Thread.sleep(150)
                val body = mapOf("loginId" to "staff001", "sealed" to b.seal("/api/auth/login", mapOf("password" to USER_PW)))
                assertEquals(200, b.post("/api/auth/login", body, ua?.let { mapOf("User-Agent" to it) } ?: emptyMap()).status)
            }

        fun unusual(b: Browser) =
            b
                .post("/api/dashboard")
                .body["common"]["unusual"]
                .values()
                .map { it.asString() }

        // 처음 보는 브라우저 · OS 로 로그인한 다음, 평소 환경으로 로그인하면 직전 로그인을 알린다 (docs/16. 화면.md §2-9)
        loginWith(firefox)
        assertEquals(listOf("브라우저", "OS"), unusual(loginWith(null)))
        // 직전 로그인이 평소 환경이면 알리지 않는다
        assertEquals(emptyList<String>(), unusual(loginWith(null)))
        // 버전만 바뀐 브라우저(업데이트)는 평소와 같다 — 이미 90일 안에 Firefox 로 로그인한 적이 있다
        loginWith(firefoxNewer)
        assertEquals(emptyList<String>(), unusual(loginWith(null)))
    }

    @Test
    @Order(83)
    fun `잠금 해제 요청 — 응답은 하나, 잠긴 계정에 맞는 비밀번호일 때만 한 줄, owner 이상이 자기보다 낮은 등급만 승인 · 반려, 7일이 지나거나 다른 길로 풀리면 만료`() {
        val path = backoffice.server.account.UnlockRequestController.PATH
        val guest = Browser(port)

        fun ask(
            id: String,
            pw: String,
        ) = guest.post(path, mapOf("loginId" to id, "sealed" to guest.seal(path, mapOf("password" to pw))))

        fun rows(
            id: String,
            status: String = "PENDING",
        ) = jdbc
            .sql("SELECT COUNT(*) FROM bo_unlock_request WHERE login_id = ? AND status = ?")
            .params(id, status)
            .query(Long::class.java)
            .single()

        fun failures(id: String) =
            jdbc
                .sql("SELECT failed_count FROM bo_account WHERE login_id = ?")
                .param(id)
                .query(Int::class.java)
                .single()

        fun requestId(id: String) =
            jdbc
                .sql("SELECT id FROM bo_unlock_request WHERE login_id = ? AND status = 'PENDING'")
                .param(id)
                .query(Long::class.java)
                .single()
                .toString()

        // 1) 잠기지 않은 계정 — 맞는 비밀번호여도 쌓이지 않는다. 응답은 200 · 고정 문구
        val first = ask("staff001", USER_PW)
        assertEquals(200, first.status, first.toString())
        assertEquals(backoffice.server.account.UnlockRequestController.DONE, first.message())
        assertEquals(0L, rows("staff001"))

        // 2) 5회 실패로 잠근 뒤 — 틀린 비밀번호 · 없는 ID 는 같은 응답, 줄 없음, 실패 횟수는 그대로
        repeat(5) { Browser(port).login("staff001", "Wrong!2026aa") }
        assertEquals("ACCOUNT_LOCKED", Browser(port).login("staff001", USER_PW).code())
        val failed = failures("staff001")
        for (r in listOf(ask("staff001", "Wrong!2026bb"), ask("nobody99", USER_PW), ask("a!", USER_PW))) {
            assertEquals(200, r.status, r.toString())
            assertEquals(first.body, r.body)
        }
        assertEquals(0L, rows("staff001"))
        assertEquals(failed, failures("staff001"))

        // 3) 맞는 비밀번호 — 한 줄. 다시 보내도 한 줄이고 응답은 같다. 요청만으로는 풀리지 않는다
        assertEquals(first.body, ask("staff001", USER_PW).body)
        assertEquals(first.body, ask("staff001", USER_PW).body)
        assertEquals(1L, rows("staff001"))
        assertEquals("ACCOUNT_LOCKED", Browser(port).login("staff001", USER_PW).code())

        // 4) 등급 규칙 — owner 는 같은 등급(owner)의 요청을 승인 · 반려하지 못하고, primary-owner 는 한다 (docs/05. 계정 그룹.md §3-6)
        val chief = po()
        val made = chief.post("/api/users/create", mapOf("loginId" to "owner002", "employeeNo" to "E-o2", "name" to "김연화", "deptCode" to "D1", "role" to "OWNER"))
        assertEquals(200, made.status, made.toString())
        assertEquals(200, chief.post("/api/users/lock", mapOf("loginId" to "owner002")).status)
        assertEquals(first.body, ask("owner002", made.body["tempPassword"].asString()).body)
        assertEquals(1L, rows("owner002"))

        val owner = Browser(port).also { assertEquals(200, it.login("owner001", USER_PW).status) }
        assertEquals(2L, owner.post("/api/dashboard").body["counts"]["unlockRequests"].asLong())
        val list = owner.post("/api/unlock/requests")
        assertEquals(200, list.status, list.toString())
        val mine = list.body.associateBy({ it["loginId"].asString() }, { it })
        assertTrue(mine.getValue("staff001")["approvable"].asBoolean())
        assertEquals("FAILED", mine.getValue("staff001")["lockedReason"].asString())
        assertFalse(mine.getValue("owner002")["approvable"].asBoolean())
        assertEquals(403, owner.post("/api/unlock/requests/approve", mapOf("id" to requestId("owner002"))).status)
        assertEquals(403, owner.post("/api/unlock/requests/reject", mapOf("id" to requestId("owner002"), "reason" to "x")).status)
        assertEquals(1L, rows("owner002"))
        assertEquals(200, chief.post("/api/unlock/requests/approve", mapOf("id" to requestId("owner002"))).status)
        assertNull(accounts.find("owner002")!!.lockedReason)
        // 목록은 owner 이상만 본다
        assertEquals(403, Browser(port).also { it.login("appr0001", USER_PW) }.post("/api/unlock/requests").status)

        // 5) 승인 — 사용자 관리의 잠금 해제와 같다: 풀리고 실패 횟수 0, 기록은 ACCOUNT_UNLOCK + 요청 번호
        val staffRequest = requestId("staff001")
        val ok = owner.post("/api/unlock/requests/approve", mapOf("id" to staffRequest))
        assertEquals(200, ok.status, ok.toString())
        assertEquals(1L, rows("staff001", "APPROVED"))
        assertEquals(0, failures("staff001"))
        assertEquals(200, Browser(port).login("staff001", USER_PW).status)
        assertEquals(404, owner.post("/api/unlock/requests/approve", mapOf("id" to staffRequest)).status)
        worker.tick()
        val records = auditRecords()
        val unlock = records.single { "\"ACCOUNT_UNLOCK\"" in it && "\"unlockRequest\":\"$staffRequest\"" in it }
        assertTrue("\"prevReason\":\"FAILED\"" in unlock && "\"actor\":\"owner001\"" in unlock, unlock)
        val asked = records.filter { "\"action\":\"UNLOCK_REQUEST\"" in it }
        assertTrue(asked.isNotEmpty())
        asked.forEach { assertTrue("\"sealed\":\"<비밀번호>\"" in it && "\"actor\":\"127.0.0.1\"" in it, it) }
        assertTrue(asked.any { "\"loginId\":\"${AuthController.NOT_AN_ID}\"" in it })

        // 6) 반려 — 사유가 있어야 하고, 반려해도 잠김은 그대로다
        assertEquals(200, owner.post("/api/users/lock", mapOf("loginId" to "appr0001")).status)
        assertEquals(first.body, ask("appr0001", USER_PW).body)
        val apprRequest = requestId("appr0001")
        assertEquals(400, owner.post("/api/unlock/requests/reject", mapOf("id" to apprRequest, "reason" to " ")).status)
        assertEquals(200, owner.post("/api/unlock/requests/reject", mapOf("id" to apprRequest, "reason" to "본인 확인 안 됨")).status)
        assertEquals(1L, rows("appr0001", "REJECTED"))
        assertEquals("ADMIN", accounts.find("appr0001")!!.lockedReason)

        // 7) 만료 — 7일 넘게 대기한 요청은 조회할 때 닫힌다
        assertEquals(first.body, ask("appr0001", USER_PW).body)
        jdbc.sql("UPDATE bo_unlock_request SET requested_at = ${backoffice.server.db.DbTime.minusDays(8)} WHERE login_id = 'appr0001' AND status = 'PENDING'").update()
        val expired = owner.post("/api/unlock/requests").body.filter { it["loginId"].asString() == "appr0001" }
        assertTrue(expired.any { it["status"].asString() == "EXPIRED" }, expired.toString())
        assertEquals(0L, rows("appr0001"))

        // 8) 다른 길(사용자 관리의 해제)로 풀리면 기다리던 요청도 만료로 닫는다 — 다시 잠긴 뒤 옛 요청으로 풀리지 않게
        assertEquals(first.body, ask("appr0001", USER_PW).body)
        assertEquals(1L, rows("appr0001"))
        assertEquals(200, owner.post("/api/users/unlock", mapOf("loginId" to "appr0001")).status)
        assertEquals(0L, rows("appr0001"))
        assertEquals(2L, rows("appr0001", "EXPIRED"))
    }
}
