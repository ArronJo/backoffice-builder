package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** 문서의 기본 검사 — 잠긴 문서(DRM · 비밀번호)와 링크 · 개체가 든 문서는 받고, 매크로 · 프로그램 실행 연결 · 확장자와 다른 내용은 거절한다 */
class OfficeDocumentTest {
    private val ooxml = "application/vnd.openxmlformats-officedocument"

    private fun docx(
        vararg more: Pair<String, String>,
        types: String =
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="bin" ContentType="$ooxml.oleObject"/>
            <Override PartName="/word/document.xml" ContentType="$ooxml.wordprocessingml.document.main+xml"/></Types>""",
        raw: Map<String, ByteArray> = emptyMap(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val texts = listOf("[Content_Types].xml" to types, "word/document.xml" to "<w/>") + more
        ZipOutputStream(out).use { z ->
            for ((name, data) in texts.map { it.first to it.second.toByteArray() } + raw.toList()) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** 머리글 512바이트 + 목록 — 이름만 있는 OLE */
    private fun ole(vararg names: String): ByteArray {
        val raw = ByteArray(512 + 128 * 4)
        "d0cf11e0a1b11ae1".hexToByteArray().copyInto(raw)
        for ((i, name) in names.withIndex()) {
            val at = 512 + 128 * (i + 1)
            name.toByteArray(Charsets.UTF_16LE).copyInto(raw, at)
            raw[at + 66] = 2
        }
        return raw
    }

    private fun pdf(
        password: String?,
        script: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            if (script) doc.documentCatalog.openAction = PDActionJavaScript("app.alert(1)")
            if (password != null) doc.protect(StandardProtectionPolicy("owner", password, AccessPermission()))
            doc.save(out)
        }
        return out.toByteArray()
    }

    private fun ok(
        name: String,
        raw: ByteArray,
    ) = assertEquals(raw, AttachmentInspector().inspect(name, raw).bytes, name)

    private fun no(
        name: String,
        raw: ByteArray,
    ) = assertThrows(ApiException::class.java, { AttachmentInspector().inspect(name, raw) }, name)

    @Test
    fun `DRM 문서는 받고, 표시만 붙여 다른 프로그램이 그냥 여는 파일은 거절한다`() {
        val drm = "SCDSA004".toByteArray() + Random(1).nextBytes(100_000)
        for (ext in listOf("docx", "xlsx", "pptx", "pdf", "hwp", "hwpx", "txt", "csv")) {
            ok("a.$ext", drm)
            ok("a.$ext", drm.copyOf(2000))
        }
        for (ext in listOf("png", "zip", "exe", "html")) no("a.$ext", drm)
        no("a.pdf", "SCDSA004\n".toByteArray() + pdf(null, script = true))
        no("a.docx", "SCDSA004".toByteArray() + docx())
    }

    @Test
    fun `비밀번호가 걸린 오피스 문서는 받고, 옛 형식 · 매크로가 함께 든 것은 거절한다`() {
        for (ext in listOf("docx", "xlsx", "pptx")) ok("a.$ext", ole("EncryptedPackage", "EncryptionInfo"))
        no("a.xlsx", ole("Workbook"))
        for (extra in listOf("Workbook", "WordDocument", "_VBA_PROJECT")) no("a.xlsx", ole("EncryptedPackage", extra))
    }

    @Test
    fun `링크 · 외부 연결 · 필드 · 개체가 든 문서와 문서보안을 푼 표시가 붙은 문서는 받는다`() {
        val rel = """<Relationships><Relationship Id="r1" Type="t/image" Target="https://example.invalid" TargetMode="External"/></Relationships>"""
        ok(
            "a.docx",
            docx(
                "word/_rels/document.xml.rels" to rel,
                "word/embeddings/o.bin" to "x",
                "word/header1.xml" to "<w:hdr xmlns:w=\"$W\"><w:instrText>LINK a</w:instrText></w:hdr>",
            ),
        )
        ok("a.docx", docx() + "00534344535a50010000000000000000".hexToByteArray())
        ok("a.csv", "이름,값\n=A1+B1,=HYPERLINK(\"https://example.com\")\n".toByteArray())
        for ((type, target) in listOf(
            "attachedTemplate" to "file:///C:\\t\\Normal.dotm",
            "attachedTemplate" to "Normal.dotm",
            "oleObject" to "file:///\\\\server\\a.xlsx",
            "externalLinkPath" to "https://example.com/b.xlsx",
            "hyperlink" to "file:///C:\\a.xlsx",
        )) {
            ok("a.docx", docx("word/_rels/document.xml.rels" to rel(type, target)))
        }
    }

    private fun rel(
        type: String,
        target: String,
        mode: String = "External",
    ) = """<Relationships xmlns="urn:r"><Relationship Id="r1" Type="urn:t/$type" Target="$target" TargetMode="$mode"/></Relationships>"""

    @Test
    fun `열 때 바깥 서식 · 개체를 불러오거나 프로그램을 실행하는 연결은 거절한다`() {
        for ((type, target) in listOf(
            "attachedTemplate" to "http://evil.example/t.dotm",
            "attachedTemplate" to "file:///\\\\evil\\t.dotm",
            "attachedTemplate" to "file://evil/t.dotm",
            "attachedTemplate" to "\\\\evil\\t.dotm",
            "oleObject" to "https://evil.example/a.html!",
            "oleObject" to " mhtml:http://evil.example/a.html",
            "frame" to "http://evil.example/",
            "aFChunk" to "a.rtf",
            "control" to "activeX1.xml",
        )) {
            // 표기(대문자 · 엔티티)로 바깥 표시를 숨겨도 대상으로 판정한다
            for (mode in listOf("External", "EXTERNAL", "Exter&#110;al", "Internal")) no("a.docx", docx("word/_rels/document.xml.rels" to rel(type, target, mode)))
        }
        val types = """<Types><Override PartName="/word/document.xml" ContentType="$ooxml.wordprocessingml.document.main+xml"/>"""
        for (kind in listOf("application/vnd.ms-office.activeX+xml", "text/html")) {
            no("a.docx", docx(types = "$types<Override PartName=\"/word/x\" ContentType=\"$kind\"/></Types>"))
        }
    }

    @Test
    fun `엑셀의 DDE 연결은 거절하고 다른 엑셀 참조는 받는다`() {
        fun xlsx(link: String) =
            docx(
                "xl/_rels/workbook.xml.rels" to rel("externalLink", "externalLinks/any.xml", "Internal"),
                "xl/externalLinks/any.xml" to link,
                types = """<Types><Override PartName="/xl/workbook.xml" ContentType="$ooxml.spreadsheetml.sheet.main+xml"/></Types>""",
            )
        ok("a.xlsx", xlsx("<externalLink><externalBook/></externalLink>"))
        no("a.xlsx", xlsx("<x:externalLink xmlns:x='urn:x'><x:ddeLink ddeService='cmd' ddeTopic='/C calc'/></x:externalLink>"))
    }

    @Test
    fun `넣은 개체의 매크로 · DDE 도 거절한다`() {
        fun put(
            path: String,
            data: ByteArray,
        ) = docx("word/_rels/document.xml.rels" to rel("package", path, "Internal"), raw = mapOf("word/$path" to data))
        ok("a.docx", put("embeddings/b.docx", docx()))
        ok("a.docx", put("media/b.bin", ole("Package")))
        no("a.docx", put("embeddings/b.docx", docx("word/vbaProject.bin" to "x")))
        no("a.docx", put("media/b.docx", docx("word/header1.xml" to "<w:hdr xmlns:w=\"$W\"><w:instrText>DDEAUTO c</w:instrText></w:hdr>")))
        no("a.docx", put("media/b.bin", ole("Workbook", "_VBA_PROJECT_CUR")))
        no("a.docx", put("media/b.bin", docx("xl/vbaProject.bin" to "x")))
    }

    @Test
    fun `CSV 의 프로그램을 실행하는 수식은 UTF-16 · DRM 표시로 숨겨도 거절한다`() {
        val dde = "a,b\n1,=cmd|' /C calc'!A0\n"
        no("a.csv", dde.toByteArray())
        for (set in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) no("a.csv", "\uFEFF$dde".toByteArray(set))
        no("a.csv", "SCDSA004\n".toByteArray() + dde.toByteArray())
        ok("a.txt", dde.toByteArray())
    }

    @Test
    fun `UTF-16 으로 저장한 글자 파일은 받고, 표시만 붙인 다른 바이트는 거절한다`() {
        for (set in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) for (ext in listOf("csv", "txt")) ok("a.$ext", "\uFEFF이름\tvalue\n".toByteArray(set))
        no("a.txt", byteArrayOf(-1, -2) + ByteArray(64))
        no("a.txt", byteArrayOf(-1, -2) + "abc".toByteArray())
    }

    @Test
    fun `매크로 · 확장자와 다른 내용 · 뒤에 붙은 다른 바이트는 거절한다`() {
        no("a.docx", docx("word/vbaProject.bin" to "x"))
        no("a.xlsx", docx())
        no("a.docx", docx() + ByteArray(16))
    }

    @Test
    fun `암호를 알아야 열리는 PDF 는 받고, 암호 없이 열리는 PDF 는 안을 검사한다`() {
        ok("a.pdf", pdf("secret"))
        ok("a.pdf", pdf(""))
        no("a.pdf", pdf("", script = true))
        no("a.pdf", pdf(null, script = true))
        // 암호가 걸려도 이름은 암호화되지 않는다 — 개체 묶음 밖에 드러난 동작은 거절한다
        no("a.pdf", pdf("secret") + "\n9 0 obj << /S /JavaScript >> endobj".toByteArray())
        // 여는 순간 메모리에 펼치는 큰 개체 표는 암호 표시가 있어도 열기 전에 거절한다
        val table = "9 0 obj << /Type /XRef /Size 90000000 /W [1 4 2] /Encrypt 1 0 R >> stream"
        no("a.pdf", "%PDF-1.7\n$table\nendstream endobj\n%%EOF".toByteArray())
    }

    private companion object {
        const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    }
}
