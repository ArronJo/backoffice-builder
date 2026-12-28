package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.tukaani.xz.FinishableWrapperOutputStream
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.LZMAOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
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

    @Test
    fun `파일 이름에 쓸 수 없는 글자는 압축 안 어디서든 거절한다`() {
        val bad = "쓸 수 없는 글자"
        for (n in listOf("run.e\\xe", "a:b.txt", "a*.txt", "a?.txt", "a\".txt", "a<b>.txt", "a|b.txt", "r\u202Eexe.txt", "a\u0001.txt")) {
            // zip 은 `\` · 제어 글자를 구조 검사(ZipLayout)가 먼저 거절한다
            rejected("a.zip", zip("d/$n" to "x"))
            assertTrue(bad in rejected("a.tar", tar("d/$n")), n)
            assertTrue(bad in rejected("a.7z", sevenZ("d/$n")), n)
        }
        // 압축의 폴더 구분 `/` 와 보통 이름은 받는다
        assertEquals("application/zip", ok("a.zip", zip("폴더/보고서 (1).pdf" to "x", "a/b/c.txt" to "y")).mime)
    }

    @Test
    fun `확장자와 내용이 다르면 거절한다`() {
        val exe = "MZ".toByteArray() + ByteArray(64) + "This program cannot be run in DOS mode".toByteArray()
        assertTrue("글자 파일이 아닙니다" in rejected("a.txt", exe))
        assertTrue("글자 파일이 아닙니다" in rejected("a.csv", "a,b\n".toByteArray() + byteArrayOf(0) + "c".toByteArray()))
        for (name in listOf("a.zip", "a.7z", "a.ogg", "a.hwp", "a.ai", "a.tar")) {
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

    // ---- F16 · F21 · F2 (2026-12-21, docs/21. 파일 저장.md §4-9-1 · §4-9-6 · §4-9-7) ----

    @Test
    fun `압축 안의 매크로를 담을 수 있는 옛 오피스 · 그 밖의 형식은 거절하고 OOXML · xml · pub 은 받는다`() {
        for (n in listOf("a.doc", "a.xls", "a.ppt", "a.xlsb", "a.rtf", "a.one", "a.accdb", "a.vsdm", "a.iqy", "a.slk", "a.odt", "a.msg", "a.oft", "a.dochtml")) {
            assertTrue("실행할 수 있는 파일" in rejected("a.zip", zip(n to "x")), n)
        }
        assertTrue("실행할 수 있는 파일" in rejected("a.tar", tar("ok.txt", "old/report.XLS")))
        assertEquals("application/zip", ok("a.zip", zip("a.docx" to "x", "b.xlsx" to "x", "c.pptx" to "x", "d.xml" to "<a/>", "id_rsa.pub" to "ssh-ed25519 x")).mime)
    }

    @Test
    fun `압축 안에 이름이 없는 항목이 있으면 거절한다`() {
        assertTrue("이름이 없는 항목" in rejected("a.zip", zip("ok.txt" to "x", "" to "x")))
        assertTrue("이름이 없는 항목" in rejected("a.zip", zip("  " to "x")))
        assertTrue("이름이 없는 항목" in rejected("a.tar", tar("ok.txt", " ")))
    }

    /** zip 을 만든 뒤 [unixMode] 를 Unix 에서 만든 항목의 바깥 속성으로 적는다 */
    private fun zipWithMode(
        name: String,
        unixMode: Int,
        host: Int = 3,
    ): ByteArray {
        val z = zip("ok.txt" to "x", name to "target")
        val at = (z.size - 22 downTo 0).filter { z[it] == 0x50.toByte() && z[it + 1] == 0x4B.toByte() && z[it + 2] == 1.toByte() && z[it + 3] == 2.toByte() }.min()
        // 둘째 항목의 목록 자리
        val second = at + 46 + (z[at + 28].toInt() and 0xFF) + (z[at + 30].toInt() and 0xFF) + (z[at + 32].toInt() and 0xFF)
        z[second + 5] = host.toByte()
        ByteBuffer.wrap(z, second + 38, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(unixMode shl 16)
        return z
    }

    @Test
    fun `zip · 7z 안의 링크는 대상과 무관하게 거절한다`() {
        assertTrue(ZipLayout.entries(zipWithMode("lnk", 0xA1FF), 10)!!.last().link)
        assertTrue("링크" in rejected("a.zip", zipWithMode("lnk", 0xA1FF)))
        // 만든 곳을 Unix 가 아니라고 적어도(FAT · VMS · Atari · BeOS · AtheOS) 링크다 (F20)
        for (host in listOf(0, 2, 5, 16, 30)) assertTrue("링크" in rejected("a.zip", zipWithMode("lnk", 0xA1FF, host)), "$host")
        // Unix 에서 만든 보통 파일 · 폴더는 받는다
        assertEquals("application/zip", ok("a.zip", zipWithMode("doc.txt", 0x81A4)).mime)
        assertEquals("application/zip", ok("b.zip", zipWithMode("dir/", 0x41ED)).mime)

        assertTrue("링크" in rejected("a.7z", sevenZAttr("lnk", false, 0x8000 or (0xA1FF shl 16))))
        assertTrue("링크" in rejected("a.7z", sevenZAttr("lnk", false, 0x20 or 0x400)))
        assertEquals("application/x-7z-compressed", ok("a.7z", sevenZAttr("doc.txt", false, 0x8020 or (0x81A4 shl 16))).mime)
        // 폴더의 재분석 지점은 받는다 (사용자 결정 2026-12-21 — 폴더가 아닌 것만)
        assertEquals("application/x-7z-compressed", ok("b.7z", sevenZAttr("dir", true, 0x10 or 0x400)).mime)
    }

    private fun sevenZAttr(
        name: String,
        directory: Boolean,
        attributes: Int,
    ): ByteArray {
        val ch = SeekableInMemoryByteChannel()
        SevenZOutputFile(ch).use { f ->
            val e = f.createArchiveEntry(java.io.File(name), name)
            e.isDirectory = directory
            e.hasWindowsAttributes = true
            e.windowsAttributes = attributes
            f.putArchiveEntry(e)
            if (!directory) f.write("x".toByteArray())
            f.closeArchiveEntry()
        }
        return ch.array().copyOf(ch.size().toInt())
    }

    /** "이름" 은 파일, "이름 -> 대상" 은 심볼릭 링크, "이름 => 대상" 은 하드 링크 */
    private fun tarLinks(vararg specs: String): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { t ->
            for (spec in specs) {
                val sym = spec.split(" -> ")
                val hard = spec.split(" => ")
                val e =
                    when {
                        sym.size == 2 -> TarArchiveEntry(sym[0], TarConstants.LF_SYMLINK).apply { linkName = sym[1] }
                        hard.size == 2 -> TarArchiveEntry(hard[0], TarConstants.LF_LINK).apply { linkName = hard[1] }
                        else -> TarArchiveEntry(spec).apply { size = 1 }
                    }
                t.putArchiveEntry(e)
                if (e.size == 1L) t.write("x".toByteArray())
                t.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `tar 링크는 폴더 안을 가리키면 받고 밖으로 나가면 거절한다`() {
        val tar = "application/x-tar"
        assertEquals(tar, ok("a.tar", tarLinks("lib/a.so.1", "lib/a.so -> a.so.1", "a/b/l -> ../c", "c", "h => lib/a.so.1", "./x.txt")).mime)
        // 앞의 링크를 따라가도 안이다 — p/q/up 은 맨 위
        assertEquals(tar, ok("b.tar", tarLinks("p/q/up -> ../..", "x -> p/q/up/c")).mime)

        val out = "폴더 밖을 가리키는 링크"
        assertTrue(out in rejected("a.tar", tarLinks("l -> ../x")))
        assertTrue(out in rejected("a.tar", tarLinks("l -> /etc/passwd")))
        assertTrue(out in rejected("a.tar", tarLinks("l -> C:\\x")))
        assertTrue(out in rejected("a.tar", tarLinks("l -> ")))
        assertTrue(out in rejected("a.tar", tarLinks("h => ../x")))
        assertTrue(out in rejected("a.tar", tarLinks("h => /etc/passwd")))
        // 링크를 따라가면 밖 — 순서가 거꾸로여도
        assertTrue(out in rejected("a.tar", tarLinks("p/q/up -> ../..", "x -> p/q/up/..")))
        assertTrue(out in rejected("a.tar", tarLinks("x -> p/q/up/..", "p/q/up -> ../..")))
        assertTrue(out in rejected("a.tar", tarLinks("p/q/up -> ../..", "h => p/q/up/../x")))
        // 링크 아래에 놓인 항목 · 링크와 이름이 같은 항목
        assertTrue(out in rejected("a.tar", tarLinks("p/q/up -> ../..", "p/q/up/z -> ..")))
        assertTrue(out in rejected("a.tar", tarLinks("d -> e", "d/f.txt")))
        assertTrue(out in rejected("a.tar", tarLinks("d -> e", "D")))
        assertTrue(out in rejected("a.tar", tarLinks("d -> e", "d -> f")))
        // \ 를 구분자로 읽으면 밖
        assertTrue(out in rejected("a.tar", tarLinks("l -> ..\\x")))
        assertTrue("쓸 수 없는 글자" in rejected("a.tar", tarLinks("a\\b -> ../..")))
        // 고리 — 따라가기 상한
        assertTrue(out in rejected("a.tar", tarLinks("a -> b", "b -> a", "x -> a/y")))
    }

    @Test
    fun `tar 의 전역 PAX 머리글 · xstar 머리글은 거절한다`() {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { t ->
            // 전역 머리글은 putArchiveEntry 가 본문까지 쓴다
            t.putArchiveEntry(TarArchiveEntry("pax_global_header", TarConstants.LF_PAX_GLOBAL_EXTENDED_HEADER).apply { addPaxHeader("comment", "abcd") })
            t.putArchiveEntry(TarArchiveEntry("a.txt").apply { size = 1 })
            t.write("x".toByteArray())
            t.closeArchiveEntry()
        }
        assertTrue("압축 파일을 읽을 수 없습니다" in rejected("a.tar", out.toByteArray()))

        val x = tar("a.txt")
        "tar".toByteArray().copyInto(x, 508)
        x[511] = 0
        // Commons Compress 만으로는 읽힌다 — 프로그램마다 이름을 다르게 잇는 머리글
        TarArchiveInputStream(ByteArrayInputStream(x)).use { assertEquals("a.txt", it.nextEntry.name) }
        assertTrue("압축 파일을 읽을 수 없습니다" in rejected("b.tar", x))
    }

    // ---- 7z 머리글 (F2) — 시험용 7z 는 Commons Compress 가 만든 것의 머리글을 눌러 다시 싼다 ----

    private fun le(
        v: Long,
        n: Int,
    ) = ByteArray(n) { (v ushr (8 * it)).toByte() }

    /** SevenZOutputFile.writeUint64 와 같은 7z 수 표기 */
    private fun num(v: Long): ByteArray {
        var first = 0
        var mask = 0x80
        var i = 0
        while (i < 8) {
            if (v < 1L shl (7 * (i + 1))) {
                first = first or (v ushr (8 * i)).toInt()
                break
            }
            first = first or mask
            mask = mask ushr 1
            i++
        }
        return byteArrayOf(first.toByte()) + le(v, i)
    }

    private fun crc(b: ByteArray) = CRC32().apply { update(b) }.value

    /** [body] 앞에 시작 머리글을 붙인다 — 다음 머리글은 [body] 의 [headerAt] 부터 끝까지 */
    private fun sevenZFile(
        body: ByteArray,
        headerAt: Int,
    ): ByteArray {
        val next = body.copyOfRange(headerAt, body.size)
        val start = le(headerAt.toLong(), 8) + le(next.size.toLong(), 8) + le(crc(next), 4)
        return byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0, 4) + le(crc(start), 4) + start + body
    }

    /** Commons Compress 가 만든 7z 를 (묶음 자료, 평문 머리글) 로 나눈다 */
    private fun split(raw: ByteArray): Pair<ByteArray, ByteArray> {
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val off = b.getLong(12).toInt()
        val size = b.getLong(20).toInt()
        return raw.copyOfRange(32, 32 + off) to raw.copyOfRange(32 + off, 32 + off + size)
    }

    /** 단계 하나 (id, 속성) */
    private class C(
        val id: ByteArray,
        val props: ByteArray,
    )

    /** 평문 머리글 [plain] 대신 [packed] 를 [coders] 로 풀게 하는 눌린 머리글(kEncodedHeader)의 7z. [unpack] 은 단계마다의 풀린 크기 */
    private fun encoded(
        base: ByteArray,
        packed: ByteArray,
        coders: List<C>,
        unpack: List<Long>,
    ): ByteArray {
        val (data, _) = split(base)
        val h = ByteArrayOutputStream()
        h.write(0x17)
        h.write(0x06)
        h.write(num(data.size.toLong()))
        h.write(num(1))
        h.write(0x09)
        h.write(num(packed.size.toLong()))
        h.write(0)
        h.write(0x07)
        h.write(0x0B)
        h.write(num(1))
        h.write(0)
        h.write(num(coders.size.toLong()))
        for (c in coders) {
            h.write(c.id.size or 0x20)
            h.write(c.id)
            h.write(num(c.props.size.toLong()))
            h.write(c.props)
        }
        // 단계 i 의 출력이 단계 i+1 의 입력 (Folder.getOrderedCoders 순서)
        for (i in 0 until coders.size - 1) {
            h.write(num(i + 1L))
            h.write(num(i.toLong()))
        }
        h.write(0x0C)
        unpack.forEach { h.write(num(it)) }
        h.write(0)
        h.write(0)
        val body = data + packed + h.toByteArray()
        return sevenZFile(body, data.size + packed.size)
    }

    private fun lzma(
        plain: ByteArray,
        dict: Int = 1 shl 20,
    ): Pair<ByteArray, C> {
        val o = LZMA2Options().apply { dictSize = dict }
        val out = ByteArrayOutputStream()
        LZMAOutputStream(out, o, false).use { it.write(plain) }
        val props = byteArrayOf(((o.pb * 5 + o.lp) * 9 + o.lc).toByte()) + le(dict.toLong(), 4)
        return out.toByteArray() to C(byteArrayOf(3, 1, 1), props)
    }

    private fun lzma2(
        plain: ByteArray,
        dict: Int = 1 shl 20,
    ): Pair<ByteArray, C> {
        val o = LZMA2Options().apply { dictSize = dict }
        val out = ByteArrayOutputStream()
        o.getOutputStream(FinishableWrapperOutputStream(out)).use { it.write(plain) }
        val lead = Integer.numberOfLeadingZeros(dict)
        val bits = (19 - lead) * 2 + ((dict ushr (30 - lead)) - 2)
        return out.toByteArray() to C(byteArrayOf(0x21), byteArrayOf(bits.toByte()))
    }

    /** Commons Compress 만으로 열어 이름을 읽는다 — 시험 파일이 라이브러리가 받는 7z 인지 확인 */
    private fun commonsNames(raw: ByteArray): List<String> =
        SevenZFile
            .builder()
            .setSeekableByteChannel(SeekableInMemoryByteChannel(raw))
            .setMaxMemoryLimitKiB(64 * 1024)
            .get()
            .use { f -> f.entries.map { it.name } }

    private fun sevenZWith(method: SevenZMethod): ByteArray {
        val ch = SeekableInMemoryByteChannel()
        SevenZOutputFile(ch).use { f ->
            f.setContentCompression(method)
            for (n in listOf("dir/", "a.txt", "empty.txt", "b.csv")) {
                val e = f.createArchiveEntry(java.io.File(n), n)
                e.isDirectory = n.endsWith("/")
                f.putArchiveEntry(e)
                if (n == "a.txt" || n == "b.csv") f.write("내용 $n".toByteArray())
                f.closeArchiveEntry()
            }
        }
        return ch.array().copyOf(ch.size().toInt())
    }

    @Test
    fun `7z — Commons Compress 가 만든 7z 와 LZMA · LZMA2 로 눌린 머리글은 받는다`() {
        for (m in listOf(SevenZMethod.LZMA2, SevenZMethod.LZMA, SevenZMethod.COPY, SevenZMethod.DEFLATE, SevenZMethod.BZIP2)) {
            val raw = sevenZWith(m)
            assertDoesNotThrow(m.name) { SevenZHeader.check(raw) }
            assertEquals("application/x-7z-compressed", ok("a.7z", raw).mime, m.name)
        }
        val base = sevenZWith(SevenZMethod.LZMA2)
        val plain = split(base).second
        val names = commonsNames(base)
        for ((packed, coder) in listOf(lzma(plain), lzma2(plain), lzma2(plain, 48 shl 20))) {
            val raw = encoded(base, packed, listOf(coder), listOf(plain.size.toLong()))
            assertEquals(names, commonsNames(raw))
            assertDoesNotThrow { SevenZHeader.check(raw) }
            assertEquals("application/x-7z-compressed", ok("a.7z", raw).mime)
        }
    }

    @Test
    fun `7z — 머리글을 여러 단계 · Deflate · 큰 사전 · 큰 크기로 풀게 하면 풀기 전에 거절한다`() {
        val unreadable = "압축 파일을 읽을 수 없습니다"
        val base = sevenZWith(SevenZMethod.LZMA2)
        val plain = split(base).second
        val names = commonsNames(base)

        // LZMA2 두 겹 — Commons Compress 는 그대로 푼다
        val (inner, c1) = lzma2(plain)
        val (outer, c0) = lzma2(inner)
        val twice = encoded(base, outer, listOf(c0, c1), listOf(inner.size.toLong(), plain.size.toLong()))
        assertEquals(names, commonsNames(twice))
        assertTrue(unreadable in rejected("a.7z", twice))

        // Deflate 한 단계 — Commons Compress 는 그대로 푼다
        val d = ByteArrayOutputStream()
        DeflaterOutputStream(d, Deflater(Deflater.DEFAULT_COMPRESSION, true)).use { it.write(plain) }
        val deflate = encoded(base, d.toByteArray(), listOf(C(byteArrayOf(4, 1, 8), ByteArray(0))), listOf(plain.size.toLong()))
        assertEquals(names, commonsNames(deflate))
        assertTrue(unreadable in rejected("a.7z", deflate))

        // 풀린 크기 16MiB 초과 — 머리글 뒤에 0 을 붙여 눌렀다. Commons Compress 는 그대로 푼다
        val big = plain + ByteArray(SevenZHeader.MAX_HEADER_UNPACK + 1 - plain.size)
        val (bigPacked, bigCoder) = lzma2(big)
        val huge = encoded(base, bigPacked, listOf(bigCoder), listOf(big.size.toLong()))
        assertEquals(names, commonsNames(huge))
        assertTrue(unreadable in rejected("a.7z", huge))

        // 사전 64MiB 초과 — LZMA 속성의 사전 칸만 바꾼다
        val (lp, lc) = lzma(plain)
        val bigDict = C(lc.id, lc.props.copyOf().also { le(128L shl 20, 4).copyInto(it, 1) })
        assertTrue(unreadable in rejected("a.7z", encoded(base, lp, listOf(bigDict), listOf(plain.size.toLong()))))
        val dict4g = C(lc.id, lc.props.copyOf().also { le(0xFFFFFFFFL, 4).copyInto(it, 1) })
        assertTrue(unreadable in rejected("a.7z", encoded(base, lp, listOf(dict4g), listOf(plain.size.toLong()))))
        val lzma2Max = C(byteArrayOf(0x21), byteArrayOf(40))
        assertTrue(unreadable in rejected("a.7z", encoded(base, lp, listOf(lzma2Max), listOf(plain.size.toLong()))))

        // AES 로 암호화된 머리글 — 전처럼 암호로 거절
        val aes = encoded(base, lp, listOf(C(byteArrayOf(6, 0xF1.toByte(), 7, 1), ByteArray(2))), listOf(plain.size.toLong()))
        assertTrue("암호가 걸린" in rejected("a.7z", aes))
    }

    @Test
    fun `7z — 머리글의 개수 칸이 상한을 넘으면 BitSet 을 잡기 전에 거절한다`() {
        val unreadable = "압축 파일을 읽을 수 없습니다"

        fun plainHeader(vararg parts: ByteArray) = sevenZFile(parts.fold(ByteArray(0)) { a, b -> a + b }, 0)
        // 항목 수 21억 + 모든 항목에 만든 시각 — Commons Compress 는 BitSet(21억) 을 잡는다
        val files = plainHeader(byteArrayOf(0x01, 0x05), num(Int.MAX_VALUE.toLong()), byteArrayOf(0x12), num(2), byteArrayOf(1, 0), byteArrayOf(0, 0))
        assertTrue(unreadable in rejected("a.7z", files))
        // 상한 바로 위 — 항목 100,001개
        val justOver = plainHeader(byteArrayOf(0x01, 0x05), num(SevenZHeader.MAX_COUNT + 1L), byteArrayOf(0, 0))
        assertTrue(unreadable in rejected("a.7z", justOver))
        // 묶음 수 21억 + CRC 전부 있음
        val packs = plainHeader(byteArrayOf(0x01, 0x04, 0x06), num(0), num(Int.MAX_VALUE.toLong()), byteArrayOf(0x0A, 1, 0, 0, 0))
        assertTrue(unreadable in rejected("a.7z", packs))
        // 폴더 수 21억
        val folders = plainHeader(byteArrayOf(0x01, 0x04, 0x07, 0x0B), num(Int.MAX_VALUE.toLong()), byteArrayOf(0))
        assertTrue(unreadable in rejected("a.7z", folders))
    }

    @Test
    fun `7z — 입출력 0개짜리 단계를 여러 폴더에 나눠 넣어도 단계 수 합계가 상한을 넘으면 거절한다`() {
        // 폴더마다 입출력 0/0 단계(10 00 00) k-1 개 + 단순 단계 1개 — 폴더 하나의 개수 칸 · 입출력 합계는 상한 안
        fun coders(vararg perFolder: Int): ByteArray {
            val h = ByteArrayOutputStream()
            h.write(byteArrayOf(0x01, 0x04, 0x07, 0x0B))
            h.write(num(perFolder.size.toLong()))
            h.write(0)
            for (k in perFolder) {
                h.write(num(k.toLong()))
                repeat(k - 1) { h.write(byteArrayOf(0x10, 0, 0)) }
                h.write(0)
            }
            h.write(0x0C)
            repeat(perFolder.size) { h.write(num(0)) }
            h.write(byteArrayOf(0, 0, 0))
            return sevenZFile(h.toByteArray(), 0)
        }
        val full = IntArray(SevenZHeader.MAX_COUNT / 50) { 50 }
        assertDoesNotThrow { SevenZHeader.check(coders(*full)) }
        assertThrows<IOException> { SevenZHeader.check(coders(*full, 1)) }
        assertTrue("압축 파일을 읽을 수 없습니다" in rejected("a.7z", coders(*full, 1)))
        // 폴더 하나의 단계 수
        assertDoesNotThrow { SevenZHeader.check(coders(SevenZHeader.MAX_FOLDER_STREAMS)) }
        assertThrows<IOException> { SevenZHeader.check(coders(SevenZHeader.MAX_FOLDER_STREAMS + 1)) }
    }

    // ---- 7z — 라이브러리 · 7-Zip 과 다르게 읽히는 머리글 (소스 검수 2026-12-27) ----

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** 이름 목록 속성의 내용 — 바깥 표시 0 + UTF-16LE 이름들 */
    private fun nameList(vararg n: String) = n.fold(byteArrayOf(0)) { a, b -> a + b.toByteArray(Charsets.UTF_16LE) + bytes(0, 0) }

    /** 빈 항목 하나 [name] 의 평문 머리글 7z. [more] 는 이름 뒤에 붙는 속성 */
    private fun oneEntry(
        name: String,
        more: ByteArray,
    ): ByteArray {
        val names = nameList(name)
        return sevenZFile(bytes(0x01, 0x05, 1, 0x0E, 1, 0x80, 0x11) + num(names.size.toLong()) + names + more + bytes(0, 0), 0)
    }

    @Test
    fun `7z — 7-Zip 에만 보이는 이름 목록을 숨기면 거절한다`() {
        val unreadable = "압축 파일을 읽을 수 없습니다"
        assertEquals("application/x-7z-compressed", ok("a.7z", oneEntry("a.txt", ByteArray(0))).mime)
        // 80 11 — Commons Compress 는 모르는 속성 0x80(크기 17), 7-Zip 은 이름 목록. 7-Zip 26 은 run.exe 로 푼다
        val hidden = oneEntry("a.txt", bytes(0x80, 0x11, 17) + nameList("run.exe"))
        assertEquals(listOf("a.txt"), commonsNames(hidden))
        assertTrue(unreadable in rejected("a.7z", hidden))
        // 이름 목록이 두 번 · 속성이 적힌 크기에서 끝나지 않음
        assertTrue(unreadable in rejected("a.7z", oneEntry("a.txt", bytes(0x11, 13) + nameList("b.txt"))))
        assertTrue(unreadable in rejected("a.7z", oneEntry("a.txt", bytes(0x15, 5, 1, 0, 0x20, 0, 0, 0))))
    }

    @Test
    fun `7z — AES 식별자 앞에 0 을 붙여도 암호가 걸린 것으로 거절한다`() {
        for (id in listOf(bytes(6, 0xF1, 7, 1), bytes(0, 6, 0xF1, 7, 1), bytes(0, 0, 0, 6, 0xF1, 7, 1))) {
            val streams = bytes(0x01, 0x04, 0x07, 0x0B, 1, 0, 1, id.size) + id + bytes(0x0C, 0, 0, 0, 0)
            assertTrue("암호가 걸린" in rejected("a.7z", sevenZFile(streams, 0)))
        }
    }

    @Test
    fun `7z — 폴더 하나에 입출력이 많으면 연결을 찾기 전에 거절한다`() {
        val n = 100_000
        val h = ByteArrayOutputStream()
        h.write(bytes(0x01, 0x04, 0x07, 0x0B, 1, 0, 1, 0x11, 0))
        repeat(2) { h.write(num(n.toLong())) }
        for (i in 0 until n - 1L) {
            h.write(num(i))
            h.write(num(i + 1))
        }
        h.write(0x0C)
        h.write(ByteArray(n))
        h.write(bytes(0, 0x08, 0, 0, 0x05, 0, 0, 0))
        assertThrows<IOException> { SevenZHeader.check(sevenZFile(h.toByteArray(), 0)) }
    }

    @Test
    fun `7z — 라이브러리가 확인한 자리와 다른 자리를 읽게 하는 CRC 개수는 거절한다`() {
        // 폴더 8개(하위 묶음 2개씩, CRC 없음) + 8개(1개씩, CRC 있음) — 확인할 때 24개, 읽을 때 16개로 센다. 그 틈 32바이트에 2GB 이름 목록을 둔다
        val h = ByteArrayOutputStream()
        h.write(bytes(0x01, 0x04, 0x07, 0x0B, 16, 0))
        repeat(16) { h.write(bytes(1, 1, 0)) }
        h.write(0x0C)
        h.write(ByteArray(16))
        h.write(bytes(0x0A, 0, 0, 0xFF) + ByteArray(32) + bytes(0))
        h.write(bytes(0x08, 0x0D) + ByteArray(8) { 2 } + ByteArray(8) { 1 } + bytes(0x09) + ByteArray(8) + bytes(0x0A, 1) + ByteArray(64))
        h.write((bytes(0, 0, 0x05, 1, 0x11) + num(0x7FFFFFF0L)).copyOf(32))
        h.write(bytes(0, 0, 0x05, 0, 0, 0))
        assertThrows<IOException> { SevenZHeader.check(sevenZFile(h.toByteArray(), 0)) }
    }

    @Test
    fun `7z — 폴더가 아닌데 이름이 빗금으로 끝나면 거절한다`() {
        assertTrue("읽을 수 없습니다" in rejected("a.7z", sevenZ("run.exe/")))
    }
}
