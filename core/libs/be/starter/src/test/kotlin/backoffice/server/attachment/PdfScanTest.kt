package backoffice.server.attachment

import backoffice.server.web.ApiException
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
}
