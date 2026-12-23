package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** 잠긴 문서(DRM · 비밀번호)와 문서에 넣은 개체 — 받을 것과, 잠긴 척 · 그림인 척하는 것 */
class OfficeObjectsTest {
    private val ooxml = "application/vnd.openxmlformats-officedocument"
    private val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val paint = "0a00030000000000c000000000000046"

    private fun zip(vararg parts: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in parts) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun types(
        part: String,
        kind: String,
    ) = "[Content_Types].xml" to
        """
        <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="bin" ContentType="$ooxml.oleObject"/>
        <Override PartName="/$part" ContentType="$ooxml.$kind.main+xml"/></Types>
        """.trimIndent().toByteArray()

    private fun xlsx(vararg more: Pair<String, ByteArray>) = zip(types("xl/workbook.xml", "spreadsheetml.sheet"), "xl/workbook.xml" to "<workbook/>".toByteArray(), *more)

    private fun pptx(
        path: String,
        data: ByteArray,
        type: String = "package",
        target: String = "../$path",
    ) = zip(
        types("ppt/presentation.xml", "presentationml.presentation"),
        "ppt/presentation.xml" to "<p/>".toByteArray(),
        "ppt/slides/_rels/slide1.xml.rels" to
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="r1" Type="$office/$type" Target="$target"/></Relationships>"""
                .toByteArray(),
        "ppt/$path" to data,
    )

    /** 머리글 512바이트 + 목록 — 맨 위 줄의 종류와 스트림 이름만 있는 OLE */
    private fun ole(
        clsid: String,
        vararg names: String,
    ): ByteArray {
        val raw = ByteArray(512 + 128 * maxOf(4, names.size + 1))
        "d0cf11e0a1b11ae1".hexToByteArray().copyInto(raw)
        raw[30] = 9
        for ((i, name) in (listOf("Root Entry") + names).withIndex()) {
            val at = 512 + 128 * i
            name.toByteArray(Charsets.UTF_16LE).copyInto(raw, at)
            raw[at + 66] = if (i == 0) 5 else 2
        }
        clsid.hexToByteArray().copyInto(raw, 512 + 80)
        return raw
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
        no("a.pdf", "SCDSA004\n%PDF-1.7\n".toByteArray() + ByteArray(100))
        no("a.docx", "SCDSA004".toByteArray() + xlsx())
        no("a.docx", "SCDSA004\nmime-version: 1.0\n".toByteArray())
        no("a.csv", drm + "\n=cmd|' /C calc'!A0\n".toByteArray())
    }

    @Test
    fun `비밀번호가 걸린 오피스 문서는 받고, 옛 형식 · 매크로 · 개체가 함께 든 것은 거절한다`() {
        val none = "0".repeat(32)
        for (ext in listOf("docx", "xlsx", "pptx")) ok("a.$ext", ole(none, "EncryptedPackage", "EncryptionInfo"))
        no("a.xlsx", ole(none, "Workbook"))
        for (extra in listOf("Workbook", "WordDocument", "_VBA_PROJECT", "\u0001Ole10Native")) no("a.xlsx", ole(none, "EncryptedPackage", extra))
        no("a.zip", ole(none, "EncryptedPackage"))
    }

    @Test
    fun `넣은 오피스 문서와 그림 개체는 받는다`() {
        ok("a.pptx", pptx("embeddings/a.xlsx", xlsx()))
        ok("a.pptx", pptx("embeddings/o.bin", ole(paint, "\u0001Ole10Native"), "oleObject"))
        ok("a.pptx", pptx("embeddings/o.bin", ole("0".repeat(32)), "oleObject"))
    }

    @Test
    fun `넣은 문서도 같은 검사를 하고, 파일을 품는 개체 · 모르는 종류 · 없는 대상은 거절한다`() {
        no("a.pptx", pptx("embeddings/a.xlsx", xlsx("xl/vbaProject.bin" to ByteArray(9))))
        no("a.pptx", pptx("embeddings/a.xlsm", xlsx()))
        no("a.pptx", pptx("media/run.exe", "MZ".toByteArray()))
        // Package · OLE 연결 · 종류 없이 내용만 · 매크로
        for (raw in listOf(
            ole("0c00030000000000c000000000000046", "\u0001Ole10Native"),
            ole("0003000000000000c000000000000046", "\u0001Ole"),
            ole("0".repeat(32), "\u0001Ole10Native"),
            ole(paint, "_VBA_PROJECT"),
        )) {
            no("a.pptx", pptx("embeddings/o.bin", raw, "oleObject"))
            no("a.pptx", pptx("media/image.png", raw, "oleObject"))
        }
        no("a.pptx", pptx("embeddings/a.xlsx", xlsx(), target = "../media/none.xlsx"))
        var deep = xlsx()
        repeat(5) { deep = pptx("embeddings/a.${if (it == 0) "xlsx" else "pptx"}", deep) }
        no("a.pptx", deep)
    }
}
