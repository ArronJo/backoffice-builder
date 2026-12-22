package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.attachment.UploadTypeSettings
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
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 업로드 파일 형식 켜기 · 끄기 (docs/21. 파일 저장.md §4-8 · §4-9) — 시스템 설정 → 업로드 판정 · 형식 안내 · 감사 로그 */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UploadTypeSettingsTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, Files.createTempDirectory("upload-type-db").resolve("t.db"))
        }

        const val PW = "Test!2026aa"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var settings: UploadTypeSettings

    private fun who(
        id: String,
        role: Role,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun board(b: Browser): String {
        val r = b.post("/api/board/create", mapOf("title" to "형식", "content" to """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"내용"}]}]}"""))
        assertEquals(200, r.status, r.toString())
        return r.body["number"].asString()
    }

    private fun zip(vararg names: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for (n in names) {
                z.putNextEntry(ZipEntry(n))
                z.write("x".toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun exts(b: Browser): List<String> {
        val a = b.post("/api/attachment-types").body["exts"]
        return (0 until a.size()).map { a[it].asString() }
    }

    @Test
    fun `켠 형식만 올라가고, 끄면 거절하고, 바꾼 기록이 감사 로그에 남는다`() {
        val owner = who("utowner1", Role.OWNER)
        val po = who("utpo1", Role.PRIMARY_OWNER)
        val n = board(owner)

        // 기본값 — 요청한 형식이 모두 켜져 있다
        val start = exts(owner)
        for (e in listOf("txt", "log", "sql", "md", "csv", "hwp", "hwpx", "ai", "gif", "bmp", "zip", "tar", "7z", "ogg", "pdf", "xlsx")) {
            assertTrue(e in start, "$e 가 기본으로 켜져 있지 않다: $start")
        }
        // rar 는 목록에서 뺐다 (2026-12-21) — 예전에 켜 둔 줄이 DB 에 남아 있어도 무시하고, 올리면 거절한다
        jdbc.sql("INSERT INTO bo_system_setting (name, enabled, updated_by, updated_at) VALUES ('upload-type:rar', 1, 'old', '2026-12-17T00:00:00.000Z')").update()
        settings.refresh()
        assertFalse("rar" in exts(owner))
        assertTrue(settings.all().keys.none { it.key == "rar" })
        val rar = owner.upload("/api/board/attachment/upload", n, "a.rar", "Rar!".toByteArray() + byteArrayOf(0x1A, 0x07, 0x01, 0x00) + ByteArray(30))
        assertEquals(400, rar.status, rar.toString())
        assertTrue("올릴 수 없는 파일 형식" in rar.message().orEmpty(), rar.toString())
        assertEquals(400, po.post("/api/system-settings/upload-type", mapOf("name" to "rar", "enabled" to true)).status)

        val up = owner.upload("/api/board/attachment/upload", n, "메모.txt", "안녕하세요\n".toByteArray())
        assertEquals(200, up.status, up.toString())
        val id = up.body["id"].asString()
        val down = owner.post("/api/board/attachment/download", mapOf("number" to n, "id" to id, "reason" to "확인"))
        assertEquals(200, down.status)
        assertTrue(down.headers["content-disposition"].orEmpty().any { it.startsWith("attachment") }, "글자 파일은 내려받기만 — ${down.headers}")
        assertTrue(down.headers["x-content-type-options"].orEmpty().contains("nosniff"))

        // 압축 안의 실행 파일은 거절
        val exe = owner.upload("/api/board/attachment/upload", n, "a.zip", zip("doc/a.txt", "setup.exe"))
        assertEquals(400, exe.status, exe.toString())
        assertTrue("실행할 수 있는 파일" in exe.message().orEmpty())

        // 메일은 zip 안에 든 것만 받는다 (2026-12-22)
        assertFalse("eml" in exts(owner))
        val mail = "From: a@example.com\r\nTo: b@example.com\r\nSubject: hi\r\n\r\nbody\r\n".toByteArray()
        assertEquals(400, owner.upload("/api/board/attachment/upload", n, "a.eml", mail).status)
        val zipped = owner.upload("/api/board/attachment/upload", n, "mail.zip", zip("a.eml"))
        assertEquals(200, zipped.status, zipped.toString())

        // primary-owner 만 바꾼다
        assertEquals(403, owner.post("/api/system-settings/upload-type", mapOf("name" to "txt", "enabled" to false)).status)
        assertEquals(400, po.post("/api/system-settings/upload-type", mapOf("name" to "exe", "enabled" to true)).status)

        val off = po.post("/api/system-settings/upload-type", mapOf("name" to "txt", "enabled" to false))
        assertEquals(200, off.status, off.toString())
        assertFalse(
            off.body["uploadTypes"]
                .let { a -> (0 until a.size()).map { a[it] } }
                .first { it["key"].asString() == "txt" }["enabled"]
                .asBoolean(),
        )
        assertFalse("txt" in exts(owner))
        val denied = owner.upload("/api/board/attachment/upload", n, "b.txt", "x\n".toByteArray())
        assertEquals(400, denied.status)
        assertTrue("올릴 수 없는 파일 형식" in denied.message().orEmpty(), denied.toString())
        // 이미 올린 파일은 그대로 내려받는다
        assertEquals(200, owner.post("/api/board/attachment/download", mapOf("number" to n, "id" to id, "reason" to "확인")).status)

        assertEquals(200, po.post("/api/system-settings/upload-type", mapOf("name" to "txt", "enabled" to true)).status)
        assertEquals(200, owner.upload("/api/board/attachment/upload", n, "c.txt", "y\n".toByteArray()).status)

        Thread.sleep(3000)
        val logged =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_audit_chain WHERE action = 'SYSTEM_SETTING_CHANGE' AND record LIKE '%upload-type:txt%'")
                .query(Long::class.java)
                .single() +
                jdbc
                    .sql("SELECT COUNT(*) FROM bo_audit_outbox WHERE record LIKE '%SYSTEM_SETTING_CHANGE%' AND record LIKE '%upload-type:txt%'")
                    .query(Long::class.java)
                    .single()
        assertTrue(logged >= 2, "형식 변경 감사 기록 $logged 건")
    }
}
