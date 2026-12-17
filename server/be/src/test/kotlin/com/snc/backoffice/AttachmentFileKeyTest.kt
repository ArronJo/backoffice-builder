package com.snc.backoffice

import backoffice.crypto.AesGcmCipher
import backoffice.crypto.KeyFiles
import backoffice.crypto.TestKeyFiles
import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.attachment.AttachmentRekey
import backoffice.server.attachment.UploadCipher
import backoffice.server.auth.Role
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files
import java.nio.file.Path

/**
 * 첨부 파일 키 (docs/21. 파일 저장.md §3-2 · §3-7 · §6-5) — 파일마다 다른 키, 지우면 키가 DB 파일에 남지 않는다,
 * 옛 방식 파일을 바꾼다, 공용 키를 바꾸면 파일 키 · 이름만 다시 감싼다.
 * 공용 키는 kid 2 가 쓰는 키이고 kid 1 은 바꾸기 전 키(풀기 전용)다
 */
@SpringBootTest(classes = [Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AttachmentFileKeyTest {
    companion object {
        private lateinit var keyDir: Path
        private lateinit var db: Path

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            db = Files.createTempDirectory("attach-key-db").resolve("t.db")
            keyDir = TestKeys.register(r, db)
            val active = TestKeyFiles.secret(keyDir, "upload-file-aes-256-kid2.key", KeyFiles.Purpose.UPLOAD_FILE, 2)
            r.add("backoffice.keys.upload") { active.toString() }
            r.add("backoffice.keys.upload-previous") { keyDir.resolve("upload-file-aes-256-kid1.key").toString() }
        }

        const val PW = "Test!2026aa"
        const val MARK = "FILE-KEY-MARKER-91c2"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var upload: UploadCipher

    @Autowired lateinit var rekey: AttachmentRekey

    /** 바꾸기 전 공용 키(kid 1)만 든 암호기 — 옛 방식 자료를 만든다 */
    private val oldCipher by lazy {
        AesGcmCipher(listOf(KeyFiles.readSecret(keyDir.resolve("upload-file-aes-256-kid1.key"), KeyFiles.Purpose.UPLOAD_FILE, needsKid = true)), 1)
    }

    private fun owner() =
        Browser(port).also {
            if (accounts.find("fkowner1") == null) accounts.insert("fkowner1", hasher.hash(PW), Role.OWNER, "E-fk", "직원", "D1", "t", null)
            assertEquals(200, it.login("fkowner1", PW).status)
        }

    private fun pdf() =
        (
            "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 9999 0 R /Title ($MARK) >>\nendobj\n" +
                "9999 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"
        ).toByteArray()

    private fun board(b: Browser): String {
        val r = b.post("/api/board/create", mapOf("title" to "파일 키", "content" to """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"내용"}]}]}"""))
        assertEquals(200, r.status, r.toString())
        return r.body["number"].asString()
    }

    private fun uploadOne(b: Browser): Pair<String, String> {
        val n = board(b)
        val r = b.upload("/api/board/attachment/upload", n, "a.pdf", pdf())
        assertEquals(200, r.status, r.toString())
        return n to r.body["id"].asString()
    }

    private fun body(
        n: String,
        id: String,
    ): Path = keyDir.resolve("uploads/board/$n/$id.bin")

    private fun column(
        id: String,
        name: String,
    ): ByteArray? =
        jdbc
            .sql("SELECT $name FROM bo_attachment WHERE id = ?")
            .param(id)
            .query { rs, _ -> rs.getBytes(1) }
            .single()

    private fun download(
        b: Browser,
        n: String,
        id: String,
    ) = b.postRaw("/api/board/attachment/download", mapOf("number" to n, "id" to id, "reason" to "확인"))

    private fun contains(
        hay: ByteArray,
        needle: ByteArray,
    ): Boolean = (0..hay.size - needle.size).any { i -> needle.indices.all { hay[i + it] == needle[it] } }

    @Test
    fun `새로 올린 파일은 파일마다 다른 키로 암호화하고, 그 키는 공용 키로 감싸 DB 에 둔다`() {
        val b = owner()
        val (n1, a) = uploadOne(b)
        val (n2, c) = uploadOne(b)
        val keyA = requireNotNull(column(a, "file_key"))
        assertEquals(2, AesGcmCipher.kidOf(keyA), "파일 키는 지금 공용 키(kid 2)로 감싼다")
        val bodyA = Files.readAllBytes(body(n1, a))
        assertEquals(AesGcmCipher.ONE_TIME_KID, AesGcmCipher.kidOf(bodyA), "본문 머리의 키 ID 칸이 0 — 파일 키로 암호화했다")
        assertFalse(MARK in String(bodyA, Charsets.ISO_8859_1))
        // 공용 키로는 본문이 풀리지 않는다 — 파일 키가 있어야 한다
        assertThrows<AesGcmCipher.DecryptException> { upload.cipher.decrypt("attachment:$a", bodyA) }
        // 두 파일의 키가 다르다
        val plainA = upload.cipher.decrypt("attachment-key:$a", keyA)
        val plainC = upload.cipher.decrypt("attachment-key:$c", requireNotNull(column(c, "file_key")))
        assertFalse(plainA.contentEquals(plainC))
        assertTrue(MARK in download(b, n1, a).second)
        assertTrue(MARK in download(b, n2, c).second)
    }

    @Test
    fun `파일을 지우면 감싼 파일 키가 DB 파일과 WAL 에 남지 않아, 디스크에 남은 본문을 풀 수 없다`() {
        val b = owner()
        val (n, id) = uploadOne(b)
        val wrapped = requireNotNull(column(id, "file_key"))
        val leftover = Files.readAllBytes(body(n, id))
        assertEquals(1L, jdbc.sql("PRAGMA secure_delete").query(Long::class.java).single(), "지운 행을 0 으로 덮는 설정이 켜져 있다")

        assertEquals(200, b.post("/api/board/attachment/delete", mapOf("number" to n, "id" to id)).status)
        assertFalse(Files.exists(body(n, id)))
        for (f in listOf(db, Path.of("$db-wal"))) {
            if (!Files.exists(f)) continue
            assertFalse(contains(Files.readAllBytes(f), wrapped), "지운 파일 키가 ${f.fileName} 에 남았다")
        }
        // 디스크 · 스냅샷에 남은 본문 사본 — 공용 키로는 풀리지 않고, 파일 키는 이제 어디에도 없다
        assertThrows<AesGcmCipher.DecryptException> { upload.cipher.decrypt("attachment:$id", leftover) }
    }

    @Test
    fun `옛 방식(공용 키로 본문 암호화) 파일은 내려받을 수 있고, 키 정리가 파일 키 방식으로 바꾼다`() {
        val b = owner()
        val (n, id) = uploadOne(b)
        // 옛 방식으로 되돌린다 — 바꾸기 전 공용 키(kid 1)로 본문 · 이름을 암호화하고 파일 키를 비운다
        val plain = download(b, n, id).second.toByteArray(Charsets.ISO_8859_1)
        Files.write(body(n, id), oldCipher.encrypt("attachment:$id", pdf()))
        jdbc.sql("UPDATE bo_attachment SET file_key = NULL, name = ? WHERE id = ?").params(oldCipher.encrypt("attachment-name:$id", "a.pdf".toByteArray()), id).update()
        assertTrue(MARK in download(b, n, id).second, "옛 방식 파일도 내려받는다")

        val counts = rekey.run()
        assertEquals(1, counts["converted"], counts.toString())
        assertEquals(1, counts["name"], counts.toString())
        assertEquals(AesGcmCipher.ONE_TIME_KID, AesGcmCipher.kidOf(Files.readAllBytes(body(n, id))))
        assertEquals(2, AesGcmCipher.kidOf(requireNotNull(column(id, "file_key"))))
        assertEquals(2, AesGcmCipher.kidOf(requireNotNull(column(id, "name"))))
        assertTrue(MARK in download(b, n, id).second)
        assertTrue(plain.isNotEmpty())
        // 다시 돌리면 할 일이 없다
        assertEquals(emptyMap<String, Int>(), rekey.run())
    }

    @Test
    fun `공용 키를 바꾸면 파일 키 · 이름만 다시 감싸고 본문은 그대로 둔다`() {
        val b = owner()
        val (n, id) = uploadOne(b)
        // 바꾸기 전 키(kid 1)로 감싼 상태로 만든다
        val key = upload.cipher.decrypt("attachment-key:$id", requireNotNull(column(id, "file_key")))
        jdbc.sql("UPDATE bo_attachment SET file_key = ? WHERE id = ?").params(oldCipher.encrypt("attachment-key:$id", key), id).update()
        val before = Files.readAllBytes(body(n, id))
        assertTrue(MARK in download(b, n, id).second, "옛 키로 감싼 파일 키도 풀린다")

        val counts = rekey.run()
        assertEquals(1, counts["file_key"], counts.toString())
        assertEquals(null, counts["converted"], "본문은 다시 암호화하지 않는다")
        assertEquals(2, AesGcmCipher.kidOf(requireNotNull(column(id, "file_key"))))
        assertArrayEquals(before, Files.readAllBytes(body(n, id)))
        assertTrue(MARK in download(b, n, id).second)
    }

    @Test
    fun `CNSA 2·0 — 암호문 지문은 SHA-384 로 sha384 칸에 두고, 그 전 줄은 키 정리가 채운다`() {
        val b = owner()
        val (n, id) = uploadOne(b)
        val stored = Files.readAllBytes(body(n, id))
        val want =
            java.security.MessageDigest
                .getInstance("SHA-384")
                .digest(stored)
                .toHexString()
        assertEquals(want, String(requireNotNull(column(id, "sha384"))))
        assertEquals("", String(requireNotNull(column(id, "sha256"))), "옛 칸 sha256 은 비워 둔다")
        // 2026-12-17 전 줄 — sha384 가 없다
        jdbc.sql("UPDATE bo_attachment SET sha384 = NULL WHERE id = ?").param(id).update()
        val counts = rekey.run()
        assertEquals(1, counts["sha384"], counts.toString())
        assertEquals(want, String(requireNotNull(column(id, "sha384"))))
    }

    @Test
    fun `다른 파일의 감싼 키를 옮겨 붙이면 풀리지 않는다`() {
        val b = owner()
        val (_, a) = uploadOne(b)
        val (n2, c) = uploadOne(b)
        jdbc.sql("UPDATE bo_attachment SET file_key = ? WHERE id = ?").params(requireNotNull(column(a, "file_key")), c).update()
        val r = download(b, n2, c)
        assertTrue(r.first >= 400, "다른 파일의 키로 내려받았다 — ${r.first}")
        assertFalse(MARK in r.second)
    }
}
