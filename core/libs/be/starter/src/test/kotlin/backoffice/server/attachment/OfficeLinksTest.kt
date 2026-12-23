package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 오피스 문서의 링크 — 클릭하는 웹 · 메일 링크만 받고, 열 때 접속하는 데 쓰이면 거절한다 */
class OfficeLinksTest {
    private val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    private fun docx(
        body: String,
        target: String = "https://example.invalid/a?b=1",
        type: String = "$office/hyperlink",
        rels: String = "word/_rels/document.xml.rels",
    ): ByteArray {
        val mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in listOf(
                "[Content_Types].xml" to
                    """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Override PartName="/word/document.xml" ContentType="$mime"/></Types>""",
                rels to
                    """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId7" Type="$type" Target="$target" TargetMode="External"/></Relationships>""",
                "word/document.xml" to
                    """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="$office"
                    xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:o="urn:schemas-microsoft-com:office:office">$body</w:document>""",
            )) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun inspect(raw: ByteArray) = AttachmentInspector().inspect("a.docx", raw)

    private val link = """<w:hyperlink r:id="rId7"/>"""

    @Test
    fun `클릭하는 웹 · 메일 링크는 받는다`() {
        for (raw in listOf(
            docx(link),
            docx("""<a:hlinkClick r:id="rId7"/>"""),
            docx("""<a:picAttrSrcUrl r:id="rId7"/>"""),
            docx(link, "mailto:a@example.invalid"),
            docx(link, "HTTP://example.invalid"),
        )) {
            assertEquals(raw, inspect(raw).bytes)
        }
    }

    @Test
    fun `파일 · 다른 주소 형식 · 다른 관계 종류는 거절한다`() {
        for (target in listOf("file:///c:/a.exe", "\\\\evil\\a", "a.xlsx", "ms-word:ofe|u|http://e.invalid", "javascript:x", "http:\\\\evil\\a")) {
            assertThrows(ApiException::class.java, { inspect(docx(link, target)) }, target)
        }
        for (type in listOf("image", "attachedTemplate", "oleObject", "frame")) {
            assertThrows(ApiException::class.java, { inspect(docx(link, type = "$office/$type")) }, type)
        }
    }

    @Test
    fun `링크라고 적은 관계를 그림 · 개체 · 마우스 올리기가 부르거나 쓰는 부품이 없으면 거절한다`() {
        for (body in listOf(
            """<a:blip r:link="rId7"/>""",
            """<v:imagedata xmlns:v="urn:v" o:relid=" rId7 "/>""",
            """<a:hlinkHover r:id="rId7"/>""",
            """<w:hyperlink r:link="rId7"/>""",
        )) {
            assertThrows(ApiException::class.java, { inspect(docx(link + body)) }, body)
        }
        assertThrows(ApiException::class.java) { inspect(docx(link, rels = "word/_rels/none.xml.rels")) }
        assertThrows(ApiException::class.java) { inspect(docx(link, rels = "_rels/.rels")) }
    }
}
