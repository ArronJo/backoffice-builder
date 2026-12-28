package com.snc.backoffice

import backoffice.crypto.AesGcmCipher
import backoffice.crypto.KeyFiles
import backoffice.crypto.TestKeyFiles
import backoffice.crypto.password.PasswordHasher
import backoffice.pii.PiiType
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.AccountBatches
import backoffice.server.account.Accounts
import backoffice.server.account.HrDirectory
import backoffice.server.audit.ChainChecks
import backoffice.server.audit.ChainWorker
import backoffice.server.auth.AdDirectory
import backoffice.server.auth.Role
import backoffice.server.breach.PiiBreachSubjects
import backoffice.server.pii.Reencrypt
import com.snc.backoffice.generated.Customer
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** 백엔드 전체 검수(2026-12-28)에서 찾은 것 — 각 고장을 "안전한 동작" 으로 단언한다. 첨부 쪽은 공통 라이브러리의 첨부 시험에 있다 */
@Suppress("MagicNumber")
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(SourceReview2Test.TestDirectories::class)
class SourceReview2Test {
    @TestConfiguration
    class TestDirectories {
        @Bean
        fun ad() =
            object : AdDirectory {
                override fun authenticate(
                    loginId: String,
                    password: String,
                ) = if (password == AD_PW) AdDirectory.AdUser("AD-$loginId", "홍길동", "D1", "부서") else null

                override fun isDisabled(loginId: String): Boolean {
                    if (loginId == "adbroken") throw IOException("AD")
                    return loginId == "adgone"
                }
            }

        /** 이름에 broken 이 든 사번은 조회가 실패하고, gone 이 든 사번은 퇴사 */
        @Bean
        fun hr() =
            object : HrDirectory {
                override fun deptOf(employeeNo: String): String? {
                    if ("broken" in employeeNo) throw IOException("HR")
                    return if ("gone" in employeeNo) null else "D1"
                }
            }
    }

    companion object {
        private lateinit var oldKey: Path

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            val dir = TestKeys.register(r, Files.createTempDirectory("source-review2").resolve("t.db"))
            oldKey = dir.resolve("personal-data-aes-256-kid1.key")
            val newKey = TestKeyFiles.secret(dir, "personal-data-aes-256-kid2.key", KeyFiles.Purpose.PERSONAL_DATA, 2)
            val serviceKey = TestKeyFiles.secret(dir, "service-api-hmac-sha384.key", KeyFiles.Purpose.SERVICE_API)
            r.add("backoffice.keys.aes.files") { "$oldKey,$newKey" }
            r.add("backoffice.keys.aes.active-kid") { "2" }
            r.add("backoffice.keys.service-api") { serviceKey.toString() }
            r.add("backoffice.geo.db") { dir.resolve("ip-geo.db").toString() }
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
        }

        const val PW = "Test!2026aa"
        const val AD_PW = "Group!2026aa"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var cipher: AesGcmCipher

    @Autowired lateinit var reencrypt: Reencrypt

    @Autowired lateinit var subjects: PiiBreachSubjects

    @Autowired lateinit var batches: AccountBatches

    @Autowired lateinit var checks: ChainChecks

    @Autowired lateinit var worker: ChainWorker

    @Autowired lateinit var txm: PlatformTransactionManager

    @PersistenceContext lateinit var em: EntityManager

    private fun add(
        id: String,
        role: Role,
    ) {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", null)
    }

    private fun who(
        id: String,
        role: Role,
    ) = Browser(port).also {
        add(id, role)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun primaryOwner(): Browser {
        val id = "rv2po"
        if (accounts.primaryOwner() == null) accounts.insert(id, hasher.hash(PW), Role.PRIMARY_OWNER, "E-$id", "직원", "PRIMARY-OWNER", "t", null)
        return Browser(port).also { assertEquals(200, it.login(id, PW).status) }
    }

    private fun count(sql: String) = jdbc.sql(sql).query(Int::class.java).single()

    private fun draft(
        owner: Browser,
        extra: Map<String, Any?> = emptyMap(),
    ): String {
        val r = owner.post("/api/pii-breach/save", mapOf("kind" to "LEAK", "title" to "공지 ${System.nanoTime()}") + extra)
        assertEquals(200, r.status, r.toString())
        return r.body["number"].asString()
    }

    private fun subject(
        number: String,
        member: String,
        old: AesGcmCipher,
    ) {
        jdbc
            .sql(
                "INSERT INTO bo_pii_breach_subject (breach_number, member_no, name, phone, email, items, created_at, created_by, updated_at, updated_by) " +
                    "VALUES (?, ?, ?, ?, ?, '이름', '2026-12-28T00:00:00.000Z', 't', '2026-12-28T00:00:00.000Z', 't')",
            ).params(
                number,
                old.encrypt(PiiType.CUSTOMER_ID.name, member.toByteArray()),
                old.encrypt(PiiType.NAME_KO.name, "홍길동".toByteArray()),
                old.encrypt(PiiType.PHONE.name, "010-0000-0000".toByteArray()),
                old.encrypt(PiiType.EMAIL.name, "a@example.com".toByteArray()),
            ).update()
    }

    @Test
    fun `키를 바꾸면 유출 대상자의 개인정보도 새 키로 다시 암호화하고, 회원번호가 겹쳐도 조회값 채우기가 끝난다`() {
        val number = draft(who("rv2key", Role.OWNER))
        val old = AesGcmCipher(listOf(KeyFiles.readSecret(oldKey, KeyFiles.Purpose.PERSONAL_DATA, needsKid = true)), 1)
        repeat(2) { subject(number, "M-0001", old) }

        val done = reencrypt.run()
        for (c in listOf("member_no", "name", "phone", "email")) assertEquals(2, done["bo_pii_breach_subject.$c"], done.toString())
        assertEquals(0, count("SELECT COUNT(*) FROM bo_pii_breach_subject WHERE hex(substr(name, 1, 2)) <> '0002'"))
        val name = jdbc.sql("SELECT name FROM bo_pii_breach_subject LIMIT 1").query { rs, _ -> rs.getBytes(1) }.single()
        assertEquals("홍길동", String(cipher.decrypt(PiiType.NAME_KO.name, name)))

        subjects.fillIndex()
        assertEquals(1, count("SELECT COUNT(*) FROM bo_pii_breach_subject WHERE member_index IS NOT NULL"))
    }

    @Test
    fun `키 사용 횟수 — 커밋할 때 나가는 JPA 의 수정도 센다`() {
        val r = who("rv2use", Role.OWNER).post("/api/customer/create", mapOf("name" to "홍길동", "rrn" to "740421-1234567", "phone" to "010-1234-5678"))
        assertEquals(200, r.status, r.toString())

        fun used() = count("SELECT count FROM bo_key_usage WHERE kid = 2")
        val before = used()
        TransactionTemplate(txm).executeWithoutResult {
            em
                .createQuery("SELECT c FROM Customer c WHERE c.number = :n", Customer::class.java)
                .setParameter("n", r.body["number"].asString())
                .singleResult.name = "김철수"
        }
        assertTrue(used() > before, "$before")
    }

    @Test
    fun `이미 있는 ID · IP 를 등록하면 500 이 아니라 400 으로 알린다`() {
        val owner = who("rv2dup", Role.OWNER)
        val r =
            owner.post(
                "/api/users/create",
                mapOf("loginId" to "rv2dup", "employeeNo" to "E1", "name" to "직원", "deptCode" to "D1", "role" to "USER"),
            )
        assertEquals(400 to "이미 있는 ID 입니다.", r.status to r.message(), r.toString())
        val po = primaryOwner()
        val block = mapOf("kind" to "BLOCK", "target" to "IP", "entry" to "203.0.113.77", "memo" to "시험")
        assertEquals(200, po.post("/api/ip-policy/add", block).status)
        val again = po.post("/api/ip-policy/add", block + ("memo" to "시험 둘"))
        assertEquals(400, again.status, again.toString())
    }

    @Test
    fun `AD — 막힌 ID 는 비밀번호가 맞아도 본인 확인을 지나지 못하고 막힘도 지워지지 않는다`() {
        add("rv2appr", Role.OWNER)
        val b = Browser(port)
        assertEquals(200, b.login("rv2ad", AD_PW).status)
        jdbc
            .sql("INSERT INTO bo_unknown_login (login_id, failed_count, blocked_at, updated_at) VALUES ('rv2ad', 5, '2026-12-28T00:00:00.000Z', '2026-12-28T00:00:00.000Z')")
            .update()
        val path = "/api/pii-access/request"
        val r = b.post(path, mapOf("kind" to "PII_VIEW", "target" to "customer", "approver" to "rv2appr", "sealed" to b.seal(path, mapOf("password" to AD_PW))))
        assertEquals("ACCOUNT_LOCKED", r.code(), r.toString())
        assertEquals(1, count("SELECT COUNT(*) FROM bo_unknown_login WHERE login_id = 'rv2ad' AND blocked_at IS NOT NULL"))
    }

    @Test
    fun `감사 체인 검증 — 칸의 형식을 바꿔 놓아도 멈추지 않고 어긋난 줄로 잡는다`() {
        val b = who("rv2chain", Role.USER)
        repeat(3) {
            b.post("/api/dashboard")
            Thread.sleep(120)
        }
        worker.tick()
        assertTrue(checks.verify().ok)
        val seq = jdbc.sql("SELECT seq FROM bo_audit_chain ORDER BY seq LIMIT 1 OFFSET 1").query(Long::class.java).single()
        for ((column, bad) in listOf("record" to """{"occurredAt":{},"actor":[]}""", "record" to "[]", "kid" to "abc")) {
            val saved =
                jdbc
                    .sql("SELECT $column FROM bo_audit_chain WHERE seq = ?")
                    .param(seq)
                    .query { rs, _ -> rs.getObject(1) }
                    .single()
            try {
                jdbc.sql("UPDATE bo_audit_chain SET $column = ? WHERE seq = ?").params(bad, seq).update()
                val r = checks.verify()
                assertEquals(false to seq, r.ok to r.firstBad, "$column=$bad")
            } finally {
                jdbc.sql("UPDATE bo_audit_chain SET $column = ? WHERE seq = ?").params(saved, seq).update()
            }
        }
        assertTrue(checks.verify().ok)
    }

    @Test
    fun `계정을 지우면 결재를 기다리던 IP 차단도 풀린다 — 다른 사람 · 관리자의 차단은 남는다`() {
        add("rv2gone", Role.USER)
        val now = "2026-12-28T00:00:00.000Z"
        for ((ip, reason, by) in listOf(
            Triple("198.51.100.81", "USER_REQUEST", "rv2gone"),
            Triple("198.51.100.82", "USER_REQUEST", "someone"),
            Triple("198.51.100.83", "ADMIN", "rv2gone"),
        )) {
            jdbc.sql("INSERT INTO bo_ip_block (entry, reason, detail, created_by, created_at) VALUES (?, ?, '시험', ?, ?)").params(ip, reason, by, now).update()
            jdbc.sql("INSERT INTO bo_ip_block_request (ip, requester, reason, requested_at, status) VALUES (?, ?, '시험', ?, 'PENDING')").params(ip, by, now).update()
        }
        accounts.delete("rv2gone")
        val left = jdbc.sql("SELECT entry FROM bo_ip_block WHERE entry LIKE '198.51.100.8%' ORDER BY entry").query(String::class.java).list()
        assertEquals(listOf("198.51.100.82", "198.51.100.83"), left)
    }

    @Test
    fun `HR · AD 배치 — 한 사람을 조회하지 못해도 나머지를 처리한다`() {
        // ID 순서로 앞에 오는 계정의 조회가 실패한다
        add("aabroken", Role.USER)
        add("zzgone", Role.USER)
        batches.hrSync()
        assertNotNull(accounts.find("aabroken"))
        assertNull(accounts.find("zzgone"))

        for (id in listOf("adbroken", "adgone")) assertEquals(200, Browser(port).login(id, AD_PW).status)
        batches.adRevoke()
        val left = jdbc.sql("SELECT login_id FROM bo_session WHERE login_id IN ('adbroken', 'adgone')").query(String::class.java).list()
        assertEquals(listOf("adbroken"), left)
    }

    @Test
    fun `유출 공지의 본문 변경 해시는 감사 기록에서 가려지지 않는다`() {
        val owner = who("rv2hash", Role.OWNER)
        val number = draft(owner)
        // 해시마다 숫자가 이어진 자리가 달라 여러 번 본다
        repeat(15) {
            Thread.sleep(110)
            draft(owner, mapOf("number" to number, "occurred" to PiiBreachTest.doc("경위 $it")))
        }
        val hashes =
            jdbc
                .sql("SELECT record FROM bo_audit_outbox UNION ALL SELECT record FROM bo_audit_chain")
                .query(String::class.java)
                .list()
                .filterNotNull()
                .mapNotNull { Regex("\"occurredSha384\":\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
        assertEquals(15, hashes.size)
        for (h in hashes) assertTrue(Regex("[0-9a-f]{96}>[0-9a-f]{96}").matches(h), h)
    }

    @Test
    fun `줄이 없는 IP 위치 파일로 새로 만들기를 하면 거절하고 있던 DB 를 둔다`() {
        val po = primaryOwner()

        fun load(csv: String): String {
            val bytes = csv.toByteArray()
            val begun = po.post("/api/ip-geo/load/begin", mapOf("name" to "dbip-country-lite-2026-12.csv", "size" to bytes.size.toString()))
            assertEquals(200, begun.status, begun.toString())
            val upload = begun.body["id"].asString()
            assertEquals(200, po.upload("/api/ip-geo/load/chunk", mapOf("id" to upload, "index" to "0"), "part", bytes).status)
            assertEquals(200, po.post("/api/ip-geo/load/finish", mapOf("id" to upload, "mode" to "new")).status)
            repeat(100) {
                Thread.sleep(150)
                val state = po.post("/api/ip-geo/load/status").body["state"].asString()
                if (state != "LOADING") return state
            }
            return "TIMEOUT"
        }
        assertEquals("DONE", load("203.0.113.0,203.0.113.255,KR\n"))
        assertEquals("FAILED", load("\n"))
        val info = po.post("/api/ip-geo/info")
        assertEquals("1", info.body["meta"]["rows_in_file"].asString(), info.toString())
    }
}
