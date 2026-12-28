package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 압축 안 목록 검사 (docs/21. 파일 저장.md §4-9) — 2026-12-22 보안 점검에서 나온 것 */
class ArchiveScanTest {
    private fun rejected(scan: () -> Unit): String = assertThrows<ApiException> { scan() }.message.orEmpty()

    @Test
    fun `메일은 zip 안에 든 것만 받는다 — 직접 올리거나 tar · 7z 에 넣으면 거절한다`() {
        val inspector = AttachmentInspector()
        val all = UploadType.entries.toSet()
        assertTrue("zip 으로 압축해" in rejected { inspector.inspect("a.EML", "From: a@example.com\r\n\r\nx".toByteArray(), all) })
        assertDoesNotThrow { ArchiveScan.name("메일/a.eml", mail = true) }
        for (n in listOf("a.eml", "d/a.EML", "a.eml. ")) assertTrue("zip 으로 압축한 것만" in rejected { ArchiveScan.name(n) }, n)
        assertTrue("다른 압축 파일" in rejected { ArchiveScan.name("a.rar", mail = true) })
    }

    @Test
    fun `압축 안의 설치 · 원격 접속 · 바로가기 형식과 macOS 묶음 폴더는 거절하고 파이썬 · 인증서는 받는다`() {
        for (n in listOf("a.application", "a.Library-MS", "a.rdp", "a.jnlp", "a.theme", "a.shtml", "a.ott", "a.fodt", "a.msu")) {
            assertTrue("실행할 수 있는 파일" in rejected { ArchiveScan.name(n) }, n)
        }
        for (n in listOf("Evil.app/", "Evil.app/Contents/MacOS/Evil", "d/Setup.pkg/Contents/x", "Evil.APP./x")) {
            assertTrue("실행할 수 있는 파일" in rejected { ArchiveScan.name(n) }, n)
        }
        for (n in listOf("a.py", "ca.cer", "ca.crt", "ca.der", "id_rsa.pub", "a.xml", "my.application.d/b.txt")) assertDoesNotThrow(n) { ArchiveScan.name(n) }
        // 직접 올리는 것은 받는 형식 목록에 없어 거절한다
        val inspector = AttachmentInspector()
        for (n in listOf("a.py", "ca.cer", "ca.crt", "ca.der")) rejected { inspector.inspect(n, "x".toByteArray(), UploadType.entries.toSet()) }
    }

    @Test
    fun `내용만 암호화한 7z 도 거절한다`() {
        val ch = SeekableInMemoryByteChannel()
        SevenZOutputFile(ch, "pw".toCharArray()).use { f ->
            f.putArchiveEntry(f.createArchiveEntry(java.io.File("a.txt"), "a.txt").apply { isDirectory = false })
            f.write("x".toByteArray())
            f.closeArchiveEntry()
        }
        val raw = ch.array().copyOf(ch.size().toInt())
        // 이름 목록은 비밀번호 없이 읽힌다 — 그래서 머리글의 단계 종류로 판정한다
        val names =
            SevenZFile
                .builder()
                .setSeekableByteChannel(SeekableInMemoryByteChannel(raw))
                .get()
                .use { f -> f.entries.map { it.name } }
        assertEquals(listOf("a.txt"), names)
        assertTrue("암호" in rejected { ArchiveScan.sevenZ(raw) })
    }

    @Test
    fun `tar 의 긴 이름에 NUL 을 넣어 확장자를 숨기면 거절한다`() {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { t ->
            // 100자를 넘어야 이름이 PAX 기록에 통째로(NUL 까지) 적힌다
            val e = TarArchiveEntry("a".repeat(100) + ".exe\u0000.txt")
            e.size = 1
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            t.putArchiveEntry(e)
            t.write(byteArrayOf(1))
            t.closeArchiveEntry()
        }
        assertTrue("쓸 수 없는 글자" in rejected { ArchiveScan.tar(out.toByteArray()) })
    }

    private fun le(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte())

    private fun zipWithExtra(
        id: Int,
        data: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("lnk").apply { extra = le(id) + le(data.size) + data })
            z.write("target".toByteArray())
            z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun `zip 추가 칸이 가리키는 링크도 거절한다`() {
        assertTrue("링크" in rejected { ArchiveScan.zip(zipWithExtra(0x6c78, byteArrayOf(1, 0))) })
        assertTrue("링크" in rejected { ArchiveScan.zip(zipWithExtra(0x756e, ByteArray(4) + le(0xA1FF) + ByteArray(8))) })
        assertTrue("링크" in rejected { ArchiveScan.zip(zipWithExtra(0x000d, ByteArray(12) + "target".toByteArray())) })
        // 보통 파일의 같은 칸은 받는다
        assertDoesNotThrow { ArchiveScan.zip(zipWithExtra(0x756e, ByteArray(4) + le(0x81A4) + ByteArray(8))) }
        assertDoesNotThrow { ArchiveScan.zip(zipWithExtra(0x000d, ByteArray(12))) }
    }

    private fun le4(v: Int) = le(v) + le(v ushr 16)

    private fun zip(
        name: String,
        body: ByteArray,
    ) = ByteArrayOutputStream()
        .also { o ->
            ZipOutputStream(o).use {
                it.putNextEntry(ZipEntry(name))
                it.write(body)
                it.closeEntry()
            }
        }.toByteArray()

    private val unreadable = "압축 파일을 읽을 수 없습니다"

    @Test
    fun `zip 끝 기록을 설명 칸에 하나 더 숨기거나 ZIP64 위치 기록을 두면 거절한다`() {
        val good = zip("a.txt", "x".toByteArray())
        val end = good.size - 22

        fun comment(c: ByteArray) = good.copyOf(good.size - 2) + le(c.size) + c
        assertDoesNotThrow { ArchiveScan.zip(comment("PK 설명".toByteArray())) }
        val fake = le4(0x06054b50) + ByteArray(18)
        assertTrue(unreadable in rejected { ArchiveScan.zip(comment(fake + byteArrayOf(0))) })
        // 마지막 항목의 설명 칸에 넣은 ZIP64 위치 기록 — 목록 크기 · 설명 길이를 맞춘다
        val dir = (good[end + 16].toInt() and 0xFF) or ((good[end + 17].toInt() and 0xFF) shl 8)
        val locator = le4(0x07064b50) + ByteArray(16)
        val entry = good.copyOfRange(dir, end).also { le(20).copyInto(it, 32) }
        val tail = good.copyOfRange(end, good.size).also { le4(end - dir + 20).copyInto(it, 12) }
        assertTrue(unreadable in rejected { ArchiveScan.zip(good.copyOf(dir) + entry + locator + tail) })
        assertDoesNotThrow { ArchiveScan.zip(good.copyOf(dir) + entry + ByteArray(20) + tail) }
    }

    @Test
    fun `압축 자료가 일찍 끝나고 그 뒤에 항목을 숨긴 zip 은 거절한다`() {
        val inner = zip("run.bat", "calc".toByteArray())
        val good = zip("doc.txt", "hello".toByteArray())
        // doc.txt 의 압축 자료 뒤에 자료 설명 기록과 다른 zip 의 항목을 끼우고, 목록의 크기를 그만큼 늘린다
        val start = 30 + 7
        val end = good.size - 22
        val dir = good[end + 16].toInt() and 0xFF
        val hidden = good.copyOfRange(dir - 16, dir) + inner
        val body = good.copyOfRange(start, dir - 16)
        val evil = good.copyOf(start) + body + hidden + good.copyOfRange(dir - 16, good.size)
        val size = body.size + hidden.size
        le4(size).copyInto(evil, start + size + 8)
        le4(size).copyInto(evil, dir + hidden.size + 20)
        le4(dir + hidden.size).copyInto(evil, evil.size - 6)
        val seen = mutableListOf<String>()
        java.util.zip.ZipInputStream(evil.inputStream()).use { z ->
            while (true) seen += (z.nextEntry ?: break).name
        }
        assertEquals(listOf("doc.txt", "run.bat"), seen, "앞에서부터 읽으면 숨긴 항목이 보여야 시험이 뜻이 있다")
        assertEquals(listOf("doc.txt"), ZipLayout.entries(evil, 10)!!.map { it.name })
        assertTrue(unreadable in rejected { ArchiveScan.zip(evil) })
    }

    @Test
    fun `풀면 2GB 를 넘는 zip 은 거절한다`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("a.log"))
            val block = ByteArray(1024 * 1024)
            repeat(2049) { z.write(block) }
            z.closeEntry()
        }
        assertTrue("너무 커서" in rejected { ArchiveScan.zip(out.toByteArray()) })
    }

    private fun tar(vararg items: Pair<TarArchiveEntry, ByteArray>) =
        ByteArrayOutputStream()
            .also { o ->
                TarArchiveOutputStream(o).use { t ->
                    for ((e, b) in items) {
                        e.size = b.size.toLong()
                        t.putArchiveEntry(e)
                        t.write(b)
                        t.closeArchiveEntry()
                    }
                }
            }.toByteArray()

    @Test
    fun `tar 머리글의 검사합이 틀리거나 종류를 모르면 거절한다`() {
        val hidden = tar(TarArchiveEntry("setup.exe") to ByteArray(1))
        val raw = tar(TarArchiveEntry("a.txt") to ByteArray(1), TarArchiveEntry("notes.txt") to hidden)
        assertDoesNotThrow { ArchiveScan.tar(raw) }
        raw[1024 + 148] = '7'.code.toByte()
        assertTrue(unreadable in rejected { ArchiveScan.tar(raw) })
        assertTrue(unreadable in rejected { ArchiveScan.tar(tar(TarArchiveEntry("a.txt", 'V'.code.toByte()) to ByteArray(0))) })
        // 본문이 달린 링크
        val link = TarArchiveEntry("l", '2'.code.toByte()).apply { linkName = "a.txt" }
        assertTrue(unreadable in rejected { ArchiveScan.tar(tar(link to ByteArray(0)).also { sized(it, 512) }) })
    }

    @Test
    fun `GNU 형식 tar 도 받고, 안의 이름은 똑같이 검사한다`() {
        val inspector = AttachmentInspector()
        val all = UploadType.entries.toSet()

        // GNU tar 의 표시는 "ustar" 뒤에 빈칸 둘 · NUL 이다 — 형식 판별기가 x-gtar 로 알린다
        fun gnu(name: String) =
            tar(TarArchiveEntry(name) to ByteArray(1)).also {
                "ustar  \u0000".toByteArray().copyInto(it, 257)
                sized(it, 1)
            }
        assertEquals(
            "application/x-gtar",
            org.apache.tika
                .Tika()
                .detect(gnu("a.txt")),
        )
        assertEquals("application/x-tar", inspector.inspect("a.tar", gnu("a.txt"), all).mime)
        assertTrue("실행할 수 있는 파일" in rejected { inspector.inspect("a.tar", gnu("a.exe"), all) })
    }

    /** 첫 머리글의 크기 칸을 바꾸고 검사합을 맞춘다 */
    private fun sized(
        raw: ByteArray,
        size: Int,
    ) {
        "%011o".format(size).toByteArray().copyInto(raw, 124)
        for (i in 148 until 156) raw[i] = ' '.code.toByte()
        val sum = (0 until 512).sumOf { raw[it].toInt() and 0xFF }
        ("%06o".format(sum) + "\u0000 ").toByteArray().copyInto(raw, 148)
    }

    @Test
    fun `파일 시스템이 같은 이름으로 보는 링크를 다른 글자로 적어도 거절한다`() {
        fun out(vararg links: Pair<String, String>) = TarLinks.escapes(links.map { TarLinks.Item(it.first, it.second, null) })
        for ((made, used) in listOf("s\u00e9" to "se\u0301", "s" to "\u017f", "\u03c3" to "\u03c2", "\u00b5" to "\u03bc", "ab" to "a\u200db", "up" to "up.")) {
            assertTrue(out("p/q/$made" to "../..", "x" to "p/q/$used/.."), "$made / $used")
        }
        assertTrue(!out("p/q/a" to "../..", "x" to "p/q/b/.."))
    }

    /** 이름표 [name] 의 종류 [type] 머리글 하나 — 본문은 [body] */
    private fun header(
        type: Char,
        name: String,
        body: ByteArray,
    ): ByteArray = tar(TarArchiveEntry(name, type.code.toByte()) to body).copyOf(512 + (body.size + 511) / 512 * 512)

    @Test
    fun `tar 의 이름 머리글이 겹치거나 성긴 파일 이름을 따로 적으면 거절하고, 하나뿐인 긴 이름은 받는다`() {
        val file = tar(TarArchiveEntry("a.txt") to ByteArray(1))

        fun long(name: String) = header('L', "././@LongLink", "$name\u0000".toByteArray())

        fun pax(
            key: String,
            value: String,
        ): ByteArray {
            val rest = " $key=$value\n"
            val size = generateSequence(rest.length) { rest.length + it.toString().length }.zipWithNext().first { it.first == it.second }.first
            return header('x', "PaxHeaders/a", "$size$rest".toByteArray())
        }
        assertDoesNotThrow { ArchiveScan.tar(long("b.txt") + file) }
        assertDoesNotThrow { ArchiveScan.tar(pax("path", "b.txt") + file) }
        assertTrue("실행할 수 있는 파일" in rejected { ArchiveScan.tar(long("b.exe") + file) })
        assertTrue(unreadable in rejected { ArchiveScan.tar(long("b.exe") + long("b.txt") + file) })
        assertTrue(unreadable in rejected { ArchiveScan.tar(pax("path", "b.exe") + pax("path", "b.txt") + file) })
        assertTrue(unreadable in rejected { ArchiveScan.tar(long("b.exe") + pax("path", "b.txt") + file) })
        assertTrue(unreadable in rejected { ArchiveScan.tar(pax("GNU.sparse.name", "b.exe") + file) })
    }
}
