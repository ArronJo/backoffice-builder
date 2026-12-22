package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.auth.Role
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

/** 보안 점검(2026-12-22)에서 고친 것 — 직원 이름 · 거절한 업로드 기록 · 그림 여러 장 · 사번 글자 */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReviewFixTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, Files.createTempDirectory("review-fix").resolve("t.db"))
        }

        const val PW = "Test!2026aa"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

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
}
