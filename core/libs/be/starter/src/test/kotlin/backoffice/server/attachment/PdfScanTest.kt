package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

/** 바이트 검사의 문자열 건너뛰기 (docs/21. 파일 저장.md §4-2-1, 사용자 결정 2026-12-15) */
class PdfScanTest {
    private fun pdf(body: String) =
        (
            "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n" +
                body + "\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"
        ).toByteArray(Charsets.ISO_8859_1)

    private fun zlib(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(text.toByteArray(Charsets.ISO_8859_1)) }
        return out.toByteArray()
    }

    @Test
    fun `문자열 안의 글자는 이름이 아니다 — 본문의 Encrypt · JavaScript 글자로 정상 문서를 거절하지 않는다`() {
        val text = "3 0 obj\n<< /Type /StructElem /S /Span /ActualText (//Encrypt \\) /JavaScript \\(nested\\) (inner /Launch)) >>\nendobj"
        assertDoesNotThrow { PdfScan.check(pdf(text)) }
        // 개체 묶음 안 — 눌린 자료를 풀어 볼 때도 같다 (실제 PDF 에서 찾은 오탐)
        val packed = zlib("3 0 << /Type /StructElem /ActualText (//Encrypt) >>")
        val stream = "4 0 obj\n<< /Type /ObjStm /N 1 /First 4 /Filter /FlateDecode /Length ${packed.size} >>\nstream\n"
        val raw =
            ByteArrayOutputStream()
                .also {
                    it.write(pdf("").copyOfRange(0, pdf("").size - "\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n".length))
                    it.write(stream.toByteArray(Charsets.ISO_8859_1))
                    it.write(packed)
                    it.write("\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n".toByteArray(Charsets.ISO_8859_1))
                }.toByteArray()
        assertDoesNotThrow { PdfScan.check(raw) }
    }

    @Test
    fun `닫히지 않거나 긴 문자열은 건너뛰지 않는다 — 괄호로 뒤의 이름을 숨기지 못한다`() {
        assertThrows<ApiException> { PdfScan.check(pdf("3 0 obj\n<< /OpenAction << /S /JavaScript /JS (x) >> /T (unclosed >>\nendobj")) }
        assertThrows<ApiException> { PdfScan.check(pdf("3 0 obj\n(\n<< /S /JavaScript >>\nendobj")) }
        assertThrows<ApiException> { PdfScan.check(pdf("3 0 obj\n<< /T (" + "a".repeat(5000) + " /JavaScript ) >>\nendobj")) }
        assertThrows<ApiException> { PdfScan.check(pdf("3 0 obj\n<< /T (\\) /Encrypt >>\nendobj")) }
    }

    @Test
    fun `여는 괄호를 늘어놓아도 검사 시간이 늘지 않는다`() {
        val t0 = System.nanoTime()
        assertThrows<ApiException> { PdfScan.check(pdf("3 0 obj\n" + "(".repeat(3_000_000) + " /JavaScript\nendobj")) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(ms < 3000, "${ms}ms")
    }

    @Test
    fun `몇 바이트 만에 깨지는 자료를 stream 마다 되풀이한 30MB 파일은 시도 상한에 걸려 곧 거절된다`() {
        // 보안 점검 F10 — 전: 풀기 시도 수에 상한이 없어, 깨지는 시도마다 풀개 · 4KB 를 새로 잡고 예외를 던지며 파일 끝까지 시도했다
        val unit = "stream \n\u0000x\u009c".toByteArray(Charsets.ISO_8859_1)
        val raw = ByteArray(30 * 1024 * 1024)
        val head = "%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1)
        head.copyInto(raw)
        var i = head.size
        while (i + unit.size <= raw.size) {
            unit.copyInto(raw, i)
            i += unit.size
        }
        val t0 = System.nanoTime()
        assertThrows<ApiException> { PdfScan.check(raw) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(ms < 10_000, "${ms}ms")
    }

    @Test
    fun `스트림이 많은 정상 문서는 받는다 — 2000쪽, 쪽마다 내용 스트림 두 개`() {
        // 시도 하나의 최소 비용이 크면 이런 문서가 읽는 양 상한에 걸린다 (검증 반려 — 시도마다 256바이트를 셌을 때, 2026-12-22)
        val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
        val raw =
            PDDocument().use { doc ->
                repeat(2000) { n ->
                    val page = PDPage()
                    doc.addPage(page)
                    for (mode in listOf(PDPageContentStream.AppendMode.OVERWRITE, PDPageContentStream.AppendMode.APPEND)) {
                        PDPageContentStream(doc, page, mode, true, true).use {
                            it.beginText()
                            it.setFont(font, 12f)
                            it.newLineAtOffset(72f, 700f)
                            it.showText("$n")
                            it.endText()
                        }
                    }
                }
                ByteArrayOutputStream().also(doc::save).toByteArray()
            }
        assertDoesNotThrow { PdfScan.check(raw) }
    }

    @Test
    fun `풀다가 깨지는 자료도 그때까지 푼 양을 세고, 빈칸을 길게 둔 그림 사전을 되풀이해도 곧 끝난다`() {
        // 60KB 를 풀고 깨지는 자료 — 푼 양을 세지 않으면 12,000번에 720MB 를 풀고도 통과한다
        val bomb = zlib(" ".repeat(60_000)).let { it.copyOf(it.size - 6) + ByteArray(8) { 0x7F } }
        val unit = "stream\n".toByteArray() + bomb
        val raw = ByteArrayOutputStream().also { o -> repeat(12_000) { o.write(unit) } }.toByteArray()
        assertThrows<ApiException> { PdfScan.check("%PDF-1.4\n".toByteArray() + raw) }

        val dicts = "%obj<</Subtype/Image".repeat(2_500) + "\n>>" + " ".repeat(20_000_000)
        val t0 = System.nanoTime()
        runCatching { PdfScan.check(("%PDF-1.4\n" + dicts).toByteArray()) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(ms < 10_000, "${ms}ms")
    }

    private fun xref(
        dict: String,
        head: String = "9 0 obj",
    ) = "%PDF-1.5\n$head\n<< $dict /Length 3 >>\nstream\nabc\nendstream\nendobj\n".toByteArray()

    @Test
    fun `개체 표 스트림은 zlib 하나 · 항목 수 상한 안이어야 한다`() {
        val table = "/Type /XRef /W [1 4 1]"
        for (bad in listOf(
            "$table /Size 9 /Filter /LZWDecode",
            "$table /Size 9 /Filter [/ASCIIHexDecode /FlateDecode]",
            "/W [1 4 1] /Size 9 /Filter /RunLengthDecode",
            "$table /Size 9 /Filter 7 0 R",
            "$table /Size 100000000 /Filter /FlateDecode",
            "$table /Size 100000000",
            "$table /Size 5 /Index [0 5 9 100000000]",
            "$table /Si#7ae 100000000",
            "$table /Size 8 0 R /Index 7 0 R",
        )) {
            assertThrows<ApiException>(bad) { PdfScan.check(xref(bad)) }
        }
        assertDoesNotThrow { PdfScan.check(xref("$table /Size 90 /Index [0 5 9 1] /Filter /FlateDecode /DecodeParms << /Columns 6 /Predictor 12 >>")) }
        // 글꼴 사전의 글자 폭도 이름이 W 다
        assertDoesNotThrow { PdfScan.check("%PDF-1.5\n5 0 obj\n<< /Type /Font /W [1 [500]] >>\nendobj\n".toByteArray()) }
        val many = (1..3).joinToString("\n") { "$it 0 obj\n<< $table /Size 400000 >>\nstream\nendstream\nendobj" }
        assertThrows<ApiException> { PdfScan.check("%PDF-1.5\n$many".toByteArray()) }
    }
}
