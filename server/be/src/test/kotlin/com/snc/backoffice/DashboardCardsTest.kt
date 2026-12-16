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
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files

/**
 * 대시보드 — 업무별 카드(docs/14. 빌더 구조.md §6-14)와 꾸미기(docs/16. 화면.md §2-8).
 * 카드는 목록과 같은 권한 · 개인정보 가리기를 따르고, 배치는 계정별로 저장 · 되돌리기 · 계정 삭제 때 함께 지운다
 */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DashboardCardsTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, Files.createTempDirectory("dash-db").resolve("t.db"))
        }

        const val PW = "Test!2026aa"
        const val RRN = "900101-1234567"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    private fun who(
        id: String,
        role: Role,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun customer(
        b: Browser,
        name: String,
        vip: Boolean,
    ) {
        val r = b.post("/api/customer/create", mapOf("name" to name, "rrn" to RRN, "grade" to "A", "vip" to vip))
        assertEquals(200, r.status, r.toString())
    }

    @Test
    fun `업무 카드 — 목록 권한이 있는 사람만, 건수는 조건대로, 최근 목록의 개인정보는 가린다`() {
        val owner = who("dashown1", Role.OWNER)
        customer(owner, "홍길동", true)
        customer(owner, "김철수", false)
        customer(owner, "이영희", false)

        val user = who("dashusr1", Role.USER)
        val r = user.post("/api/customer/dashboard", emptyMap<String, Any>())
        assertEquals(200, r.status, r.toString())
        val cards = r.body["cards"].associateBy { it["label"].asString() }
        assertEquals(3L, cards.getValue("전체 고객")["count"].asLong())
        assertEquals(1L, cards.getValue("VIP 고객")["count"].asLong())
        val rows = cards.getValue("최근 등록 고객")["rows"]
        assertEquals(3, rows.size())
        assertEquals("이영희".length, rows[0]["name"].asString().length)
        for (row in rows) {
            assertFalse(RRN == row["rrn"].asString(), "주민등록번호가 가려지지 않았다 — ${row["rrn"]}")
            assertFalse("*" !in row["name"].asString(), "이름이 가려지지 않았다 — ${row["name"]}")
        }
        assertEquals(listOf("name", "rrn", "grade", "joinedOn"), r.body["columns"].values().map { it["key"].asString() })

        // 대시보드 응답의 메뉴 — 카드가 있다고 알린다
        val dash = user.post("/api/dashboard", emptyMap<String, Any>())
        val menu = dash.body["menus"].values().first { it["id"].asString() == "customer" }
        assertTrue(menu["dashboard"].asBoolean())

        // 목록 권한이 없는 등급은 카드를 받지 못한다
        assertEquals(403, who("dashapr1", Role.APPROVER).post("/api/customer/dashboard", emptyMap<String, Any>()).status)
        assertEquals(403, who("dashaud1", Role.AUDITOR).post("/api/customer/dashboard", emptyMap<String, Any>()).status)
    }

    @Test
    fun `꾸미기 — 순서 · 보이기를 저장하고 되돌리며, 틀린 값은 거절하고 계정을 지우면 함께 지운다`() {
        val user = who("dashusr2", Role.USER)
        assertTrue(user.post("/api/dashboard", emptyMap<String, Any>()).body["layout"].isNull, "저장 전에는 기본 구성")

        val cards = listOf(mapOf("id" to "common", "visible" to true), mapOf("id" to "shortcuts", "visible" to false), mapOf("id" to "menu:customer:2", "visible" to true))
        assertEquals(200, user.post("/api/dashboard/layout/save", mapOf("cards" to cards)).status)
        val layout = user.post("/api/dashboard", emptyMap<String, Any>()).body["layout"]
        assertEquals(listOf("common", "shortcuts", "menu:customer:2"), layout.values().map { it["id"].asString() })
        assertFalse(layout[1]["visible"].asBoolean())

        assertEquals(400, user.post("/api/dashboard/layout/save", mapOf("cards" to listOf(mapOf("id" to "<script>", "visible" to true)))).status)
        assertEquals(400, user.post("/api/dashboard/layout/save", mapOf("cards" to listOf(mapOf("id" to "common"), mapOf("id" to "common")))).status)
        assertEquals(400, user.post("/api/dashboard/layout/save", mapOf("cards" to (0..100).map { mapOf("id" to "c$it") })).status)

        assertEquals(200, user.post("/api/dashboard/layout/reset", emptyMap<String, Any>()).status)
        assertTrue(user.post("/api/dashboard", emptyMap<String, Any>()).body["layout"].isNull)

        // 같은 ID 로 다시 만든 계정에 앞사람의 배치가 이어지지 않는다
        assertEquals(200, user.post("/api/dashboard/layout/save", mapOf("cards" to cards)).status)
        accounts.delete("dashusr2")
        assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM bo_dashboard_layout WHERE login_id = 'dashusr2'").query(Long::class.java).single())
    }
}
