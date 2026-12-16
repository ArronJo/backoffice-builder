package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.audit.ChainWorker
import backoffice.server.auth.Role
import com.snc.backoffice.Application
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files

/** 빌더가 정의 파일(definitions/customer.yaml)로 만든 코드가 공통 라이브러리 정책과 함께 도는지 본다 */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GeneratedCustomerTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) = TestKeys.register(r, Files.createTempDirectory("sample-db").resolve("t.db"))

        const val PW = "Test!2026aa"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var worker: ChainWorker

    private fun who(
        id: String,
        role: Role,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    @Test
    fun `생성된 고객 API — 권한 · 암호화 저장 · 응답 마스킹 · 다운로드 기록 · 결재 기능`() {
        val owner = who("owner001", Role.OWNER)
        val user = who("user0001", Role.USER)
        val body =
            mapOf(
                "name" to "홍길동",
                "rrn" to "740421-1234567",
                "phone" to "010-1234-5678",
                "grade" to "VIP",
                "joinedOn" to "2026-10-30",
                "vip" to true,
                "limitAmount" to "12345678123456789.50",
            )

        assertEquals("DENIED", user.post("/api/customer/create", body).code()) // create 는 owner 이상
        val created = owner.post("/api/customer/create", body)
        assertEquals(200, created.status, created.body.toString())
        val number = created.body["number"].asString()
        assertTrue(Regex("CUS-U\\d{6}-N\\d{6}").matches(number), number)
        assertEquals("홍*동", created.body["name"].asString())
        assertEquals("740421-1******", created.body["rrn"].asString())
        assertEquals("12345678123456789.50", created.body["limitAmount"].asString())

        // DB 에는 암호문 — 평문이 없다
        val raw = jdbc.sql("SELECT typeof(rrn), rrn FROM customer").query { rs, _ -> rs.getString(1) to rs.getBytes(2) }.single()
        assertEquals("blob", raw.first)
        assertTrue("740421" !in String(raw.second, Charsets.ISO_8859_1))

        val list = user.post("/api/customer/list", mapOf("grade" to "VI", "size" to "10")).body
        assertEquals(1, list["total"].asInt())
        assertEquals("홍*동", list["items"][0]["name"].asString())
        assertEquals("필수 칸", owner.post("/api/customer/create", mapOf("rrn" to "x")).message().let { if (it == "이름 을(를) 입력하세요.") "필수 칸" else it })

        // 다운로드 — 사유 없으면 거절, 있으면 CSV + 감사 로그의 download 칸
        assertEquals("다운로드 사유를 입력하세요.", owner.post("/api/customer/download", mapOf<String, Any>()).message())
        val csvRes = owner.postRaw("/api/customer/download", mapOf("reason" to "분기 점검"))
        assertEquals(200, csvRes.first)
        assertTrue("홍*동" in csvRes.second && "740421-1234567" !in csvRes.second, csvRes.second)
        worker.tick()
        val dl = jdbc.sql("SELECT record FROM bo_audit_chain WHERE action = 'FILE_DOWNLOAD' AND result = 'SUCCESS'").query(String::class.java).single()
        assertTrue(""""download":{"reason":"분기 점검","items":[""" in dl && """"fileFormat":"csv","encrypted":"false"""" in dl, dl)

        // delete 는 owner + approval — owner 는 결재 없이, 사용자는 minRole 에서 막힌다
        assertEquals(403, user.post("/api/customer/delete", mapOf("number" to number)).status)
        assertEquals(200, owner.post("/api/customer/delete", mapOf("number" to number)).status)

        // 메뉴 — 사용자에게는 쓸 수 있는 기능만
        val menus = user.post("/api/dashboard").body["menus"]
        assertEquals("[\"detail\",\"list\"]", menus.values().first { it["id"].asString() == "customer" }["features"].toString())
    }
}
