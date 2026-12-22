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
}
