package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 첨부 형식 목록 · 검사 수준 (docs/21. 파일 저장.md §4-8 · §4-9) */
class UploadTypeTest {
    private val inspector = AttachmentInspector()
    private val all = UploadType.entries.toSet()

    private fun ok(
        name: String,
        raw: ByteArray,
    ) = inspector.inspect(name, raw, all)

    private fun rejected(
        name: String,
        raw: ByteArray,
        allowed: Set<UploadType> = all,
    ): String = assertThrows<ApiException> { inspector.inspect(name, raw, allowed) }.message.orEmpty()

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((n, body) in entries) {
                z.putNextEntry(ZipEntry(n))
                z.write(body.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun tar(vararg names: String): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { t ->
            for (n in names) {
                val e = TarArchiveEntry(n)
                e.size = 1
                t.putArchiveEntry(e)
                t.write(byteArrayOf('x'.code.toByte()))
                t.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    private fun sevenZ(vararg names: String): ByteArray {
        val ch = SeekableInMemoryByteChannel()
        SevenZOutputFile(ch).use { f ->
            for (n in names) {
                val e = f.createArchiveEntry(java.io.File(n), n)
                e.size = 1
                e.isDirectory = false
                f.putArchiveEntry(e)
                f.write(byteArrayOf('x'.code.toByte()))
                f.closeArchiveEntry()
            }
        }
        return ch.array().copyOf(ch.size().toInt())
    }

    private val gif = Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7")

    private fun bmp(): ByteArray {
        val b = ByteBuffer.allocate(BMP_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b
            .put('B'.code.toByte())
            .put('M'.code.toByte())
            .putInt(BMP_SIZE)
            .putInt(0)
            .putInt(BMP_HEADER)
        b
            .putInt(BMP_INFO)
            .putInt(1)
            .putInt(1)
            .putShort(1)
            .putShort(BMP_BITS)
            .putInt(0)
            .putInt(BMP_PIXEL)
            .putInt(0)
            .putInt(0)
            .putInt(0)
            .putInt(0)
        b.putInt(-1)
        return b.array()
    }

    @Test
    fun `요청한 형식이 모두 내용 판별을 지나 올라간다`() {
        val samples =
            linkedMapOf(
                "a.txt" to "안녕하세요\n".toByteArray(),
                "a.log" to "2026-12-17 INFO 시작\n".toByteArray(),
                "a.sql" to "SELECT 1;\n".toByteArray(),
                "a.md" to "# 제목\n".toByteArray(),
                "a.csv" to "이름,나이\n홍길동,3\n".toByteArray(),
                "a.eml" to "From: a@example.com\r\nTo: b@example.com\r\nSubject: hi\r\nDate: Wed, 17 Dec 2026 10:00:00 +0900\r\nMIME-Version: 1.0\r\n\r\nbody\r\n".toByteArray(),
                "a.gif" to gif,
                "a.bmp" to bmp(),
                "a.hwp" to OLE + ByteArray(504) + "HWP Document File".toByteArray() + ByteArray(1000),
                "a.hwpx" to hwpx(),
                "a.ai" to "%PDF-1.6\n1 0 obj\n<</Creator(Adobe Illustrator 28.0)>>\nendobj\n%%EOF\n".toByteArray(),
                "b.ai" to "%!PS-Adobe-3.0\n%%Creator: Adobe Illustrator(R) 8.0\n%%EOF\n".toByteArray(),
                "a.ogg" to "OggS".toByteArray() + byteArrayOf(0, 2) + ByteArray(20) + "\u0001vorbis".toByteArray() + ByteArray(30),
                "a.zip" to zip("문서/보고서.docx" to "x", "그림.png" to "y"),
                "a.tar" to tar("dir/a.txt", "b.csv"),
                "a.7z" to sevenZ("a.txt", "dir/b.pdf"),
            )
        for ((name, raw) in samples) {
            val c = ok(name, raw)
            assertEquals(UploadType.ofExt(name.substringAfterLast('.'))!!.mime, c.mime, name)
            assertTrue(c.bytes.contentEquals(raw), "$name 은 원본 그대로 둔다")
        }
    }

    private fun hwpx(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            val m = ZipEntry("mimetype")
            val body = "application/hwp+zip".toByteArray()
            m.method = ZipEntry.STORED
            m.size = body.size.toLong()
            m.crc =
                java.util.zip
                    .CRC32()
                    .apply { update(body) }
                    .value
            z.putNextEntry(m)
            z.write(body)
            z.closeEntry()
            z.putNextEntry(ZipEntry("Contents/section0.xml"))
            z.write("<a/>".toByteArray())
            z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun `꺼진 형식 · 목록에 없는 형식은 거절한다`() {
        assertTrue("올릴 수 없는 파일 형식" in rejected("a.txt", "x".toByteArray(), all - UploadType.TXT))
        assertTrue("올릴 수 없는 파일 형식" in rejected("a.exe", "MZ".toByteArray()))
        assertTrue("올릴 수 없는 파일 형식" in rejected("a.svg", "<svg/>".toByteArray()))
        assertTrue("올릴 수 있는 형식이 없습니다" in rejected("a.png", gif, emptySet()))
        // rar 는 2026-12-21 목록에서 뺐다 — 안을 볼 수 없다
        assertTrue("올릴 수 없는 파일 형식" in rejected("a.rar", "Rar!".toByteArray() + byteArrayOf(0x1A, 0x07, 0x01, 0x00) + ByteArray(30)))
        assertEquals(null, UploadType.ofKey("rar"))
    }

    /** 첨부 이름 [names] 를 단 multipart 메일. [part] 로 조각 머리글을 바꿔 쓸 수 있다 */
    private fun eml(
        vararg names: String,
        part: (
            String,
        ) -> String = { "Content-Type: application/octet-stream; name=\"$it\"\r\nContent-Disposition: attachment; filename=\"$it\"\r\nContent-Transfer-Encoding: base64" },
    ): ByteArray {
        val b = StringBuilder(MAIL_HEAD + "Content-Type: multipart/mixed; boundary=\"XX\"\r\n\r\n--XX\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n본문\r\n")
        for (n in names) b.append("--XX\r\n${part(n)}\r\n\r\nQUFBQQ==\r\n")
        return b.append("--XX--\r\n").toString().toByteArray()
    }

    @Test
    fun `메일 — 문서 · 글자 첨부는 받고 원본을 그대로 둔다`() {
        val raw = eml("보고서.pdf", "메모.txt")
        val c = ok("a.eml", raw)
        assertEquals("message/rfc822", c.mime)
        assertTrue(c.bytes.contentEquals(raw))
        // 전달 메일 한 겹(안에 pdf)은 받는다
        val fwd = MAIL_HEAD + "Content-Type: multipart/mixed; boundary=\"XX\"\r\n\r\n--XX\r\nContent-Type: message/rfc822\r\n\r\n" + String(eml("a.pdf")) + "\r\n--XX--\r\n"
        assertEquals("message/rfc822", ok("b.eml", fwd.toByteArray()).mime)
    }

    @Test
    fun `메일 — 실행 파일 · 매크로 문서 · 압축 첨부는 이름을 어떻게 적어도 거절한다`() {
        assertTrue("메일 안에 실행할 수 있는 파일(.exe)" in rejected("a.eml", eml("a.pdf", "setup.exe")))
        assertTrue("실행할 수 있는 파일(.xlsm)" in rejected("a.eml", eml("보고.xlsm")))
        assertTrue("메일 안에 압축 파일(.zip)" in rejected("a.eml", eml("inner.zip")))
        assertTrue("폴더 밖" in rejected("a.eml", eml("../../x.txt")))
        // name 만 있는 조각 · RFC 2231 이어 쓰기 · 글자 인코딩 · RFC 2047 인코딩 — 풀어서 본다
        assertTrue(".exe" in rejected("a.eml", eml("x") { "Content-Type: application/octet-stream; name=\"run.exe\"" }))
        assertTrue(".exe" in rejected("a.eml", eml("x") { "Content-Type: application/octet-stream; name*0=\"a.e\"; name*1=\"xe\"" }))
        assertTrue(".exe" in rejected("a.eml", eml("x") { "Content-Disposition: attachment; filename*=UTF-8''%61%2Eexe" }))
        assertTrue(".exe" in rejected("a.eml", eml("x") { "Content-Disposition: attachment; filename=\"=?UTF-8?B?YS5leGU=?=\"" }))
        // 안을 볼 수 없게 감싼 조각
        assertTrue("암호화 · 서명" in rejected("a.eml", eml("x") { "Content-Type: application/pkcs7-mime; smime-type=enveloped-data" }))
        assertTrue("암호화 · 서명" in rejected("a.eml", eml("x") { "Content-Type: application/ms-tnef; name=\"winmail.dat\"" }))
        // 전달 메일 안의 실행 파일
        val fwd = MAIL_HEAD + "Content-Type: multipart/mixed; boundary=\"XX\"\r\n\r\n--XX\r\nContent-Type: message/rfc822\r\n\r\n" + String(eml("a.exe")) + "\r\n--XX--\r\n"
        assertTrue(".exe" in rejected("b.eml", fwd.toByteArray()))
    }

    @Test
    fun `메일 — 너무 깊이 겹치거나 조각이 너무 많거나 읽을 수 없으면 거절한다`() {
        var nested = String(eml("a.pdf"))
        repeat(MailScan.MAX_MESSAGES) { nested = MAIL_HEAD + "Content-Type: message/rfc822\r\n\r\n" + nested }
        assertTrue("너무 깊어" in rejected("a.eml", nested.toByteArray()))
        var multi = "본문\r\n"
        repeat(MailScan.MAX_NESTING + 1) { multi = "Content-Type: multipart/mixed; boundary=\"B$it\"\r\n\r\n--B$it\r\n$multi\r\n--B$it--\r\n" }
        assertTrue("너무 깊어" in rejected("b.eml", (MAIL_HEAD + multi).toByteArray()))
        assertTrue("첨부가 너무 많습니다" in rejected("c.eml", eml(*Array(MailScan.MAX_PARTS) { "f$it.txt" })))
        // 머리글 한 줄이 상한을 넘는다 — 500 이 아니라 거절
        assertTrue("메일 파일을 읽을 수 없습니다" in rejected("d.eml", eml("x") { "Content-Type: text/plain; x=\"" + "a".repeat(5000) + "\"" }))
    }

    @Test
    fun `확장자와 내용이 다르면 거절한다`() {
        val exe = "MZ".toByteArray() + ByteArray(64) + "This program cannot be run in DOS mode".toByteArray()
        assertTrue("글자 파일이 아닙니다" in rejected("a.txt", exe))
        assertTrue("글자 파일이 아닙니다" in rejected("a.csv", "a,b\n".toByteArray() + byteArrayOf(0) + "c".toByteArray()))
        for (name in listOf("a.zip", "a.7z", "a.eml", "a.ogg", "a.hwp", "a.ai", "a.tar")) {
            assertTrue("확장자와 맞지 않습니다" in rejected(name, exe), name)
        }
        // OLE 이지만 한글 서명이 없다 (옛 엑셀 · 워드)
        assertTrue("확장자와 맞지 않습니다" in rejected("a.hwp", OLE + ByteArray(2000)))
        // mimetype 이 없는 zip 을 hwpx 로
        assertTrue("확장자와 맞지 않습니다" in rejected("a.hwpx", zip("a.txt" to "x")))
        // 머리글만 있는 그림 — 그림으로 열리지 않는다
        assertTrue("이미지를 읽을 수 없습니다" in rejected("a.gif", "GIF89a".toByteArray() + ByteArray(32)))
        // 머리글이 모자라 BMP 로 판별되지도 않을 수 있다 — 어느 쪽이든 거절한다
        val fakeBmp = rejected("a.bmp", "BM".toByteArray() + ByteArray(64))
        assertTrue("이미지를 읽을 수 없습니다" in fakeBmp || "확장자와 맞지 않습니다" in fakeBmp, fakeBmp)
    }

    @Test
    fun `압축 안에 실행 파일 · 매크로 문서 · 다른 압축 · 폴더 밖 이름이 있으면 거절한다`() {
        val exe = "실행할 수 있는 파일"
        assertTrue(exe in rejected("a.zip", zip("doc/a.txt" to "x", "setup.EXE" to "MZ")))
        assertTrue(exe in rejected("a.zip", zip("a.exe. " to "MZ")))
        assertTrue(exe in rejected("a.zip", zip("run.bat" to "x")))
        assertTrue(exe in rejected("a.zip", zip("report.xlsm" to "x")))
        assertTrue(exe in rejected("a.zip", zip("page.html" to "x")))
        assertTrue("다른 압축 파일" in rejected("a.zip", zip("inner.zip" to "x")))
        assertTrue("다른 압축 파일" in rejected("a.zip", zip("inner.7z" to "x")))
        assertTrue("폴더 밖" in rejected("a.zip", zip("../../etc/x.txt" to "x")))
        assertTrue("폴더 밖" in rejected("a.zip", zip("/abs.txt" to "x")))
        assertTrue(exe in rejected("a.tar", tar("ok.txt", "bin/run.sh")))
        assertTrue("폴더 밖" in rejected("a.tar", tar("../x.txt")))
        assertTrue(exe in rejected("a.7z", sevenZ("ok.txt", "setup.msi")))
        assertTrue("다른 압축 파일" in rejected("a.7z", sevenZ("in.rar")))
    }

    @Test
    fun `읽을 수 없는 압축 · 암호 zip 은 거절한다`() {
        assertTrue("압축 파일을 읽을 수 없습니다" in rejected("a.7z", "7z".toByteArray() + byteArrayOf(0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0, 4) + ByteArray(24)))
        // 암호 표시(일반 목적 비트 0)를 켠 zip — 빈틈 없는 구조 검사가 거절한다
        val z = zip("a.txt" to "x")
        val dir = (z.size - 22 downTo 0).first { z[it] == 0x50.toByte() && z[it + 1] == 0x4B.toByte() && z[it + 2] == 1.toByte() && z[it + 3] == 2.toByte() }
        z[dir + 8] = (z[dir + 8].toInt() or 1).toByte()
        assertTrue("압축 파일을 읽을 수 없습니다" in rejected("a.zip", z))
    }

    private fun docx(prolog: String): ByteArray {
        val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        val main = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
        val types = "http://schemas.openxmlformats.org/package/2006/content-types"
        return zip(
            "[Content_Types].xml" to
                """<?xml version="1.0"?><Types xmlns="$types"><Override PartName="/word/document.xml" ContentType="$main"/></Types>""",
            "word/document.xml" to """<?xml version="1.0"?>$prolog<w:document xmlns:w="$w"><w:body><w:p><w:r><w:t>안녕</w:t></w:r></w:p></w:body></w:document>""",
        )
    }

    @Test
    fun `docx 부품에 DOCTYPE 이 있으면 엔티티를 펼치기 전에 거절한다`() {
        assertEquals(UploadType.DOCX.mime, ok("a.docx", docx("")).mime)
        // 안쪽 엔티티만 쓴다(바깥 파일 · 주소 없음) — 겹친 엔티티를 펼쳐 CPU 를 쓰는 문서의 작은 꼴
        val nested = """<!DOCTYPE w:document [<!ENTITY a "x"><!ENTITY b "&a;&a;&a;&a;"><!ENTITY c "&b;&b;&b;&b;">]>"""
        assertTrue("문서를 읽을 수 없습니다" in rejected("b.docx", docx(nested)))
        assertTrue("문서를 읽을 수 없습니다" in rejected("c.docx", docx("<!DOCTYPE w:document>")))
    }

    @Test
    fun `목록의 확장자는 겹치지 않고 실행 파일은 목록에 없다`() {
        val exts = UploadType.entries.flatMap { it.exts }
        assertEquals(exts.size, exts.toSet().size)
        assertTrue(exts.none { it in ArchiveScan.EXECUTABLE })
    }

    private companion object {
        const val MAIL_HEAD = "From: a@example.com\r\nTo: b@example.com\r\nSubject: hi\r\nDate: Wed, 17 Dec 2026 10:00:00 +0900\r\nMIME-Version: 1.0\r\n"
        const val BMP_HEADER = 54
        const val BMP_INFO = 40
        const val BMP_PIXEL = 4
        const val BMP_SIZE = BMP_HEADER + BMP_PIXEL
        const val BMP_BITS: Short = 32
        val OLE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
    }

    @Test
    fun `PDF 검사가 돌고 있으면 차례를 기다렸다가 검사한다 — 바로 503 이 아니다 (§5-13)`() {
        val slot =
            AttachmentInspector::class.java
                .getDeclaredField("pdfSlot")
                .apply { isAccessible = true }
                .get(inspector) as java.util.concurrent.Semaphore
        val pdf = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"
        slot.acquire()
        val run =
            java.util.concurrent.CompletableFuture
                .supplyAsync { inspector.inspect("a.pdf", pdf.toByteArray(), all) }
        Thread.sleep(300)
        assertTrue(!run.isDone, "자리가 없는데 기다리지 않고 끝났다")
        slot.release()
        assertEquals("application/pdf", run.get(10, java.util.concurrent.TimeUnit.SECONDS).mime)
    }
}
