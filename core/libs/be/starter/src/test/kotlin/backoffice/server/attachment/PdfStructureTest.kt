package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSString
import org.apache.pdfbox.pdfwriter.compress.CompressParameters
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream

/** PDFBox 로 문서 구조를 읽는 검사 (docs/21. 파일 저장.md §4-2-1) — 시험 PDF 는 PDFBox 로 만든다 */
class PdfStructureTest {
    private fun pdf(
        compress: Boolean = false,
        edit: (PDDocument) -> Unit = {},
    ): ByteArray {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            edit(doc)
            val out = ByteArrayOutputStream()
            doc.save(out, if (compress) CompressParameters.DEFAULT_COMPRESSION else CompressParameters.NO_COMPRESSION)
            return out.toByteArray()
        }
    }

    private fun message(raw: ByteArray) = assertThrows<ApiException> { PdfStructure.check(raw) }.message

    private val active = "스크립트 · 프로그램 실행 · 내장 파일이 든 PDF 는 올릴 수 없습니다."

    @Test
    fun `정상 문서는 두 검사를 모두 지난다`() {
        for (compress in listOf(false, true)) {
            val raw = pdf(compress)
            assertDoesNotThrow { PdfScan.check(raw) }
            assertDoesNotThrow { PdfStructure.check(raw) }
        }
    }

    @Test
    fun `열 때 스크립트를 실행하는 문서를 막는다 — 개체 묶음 안에 넣어도`() {
        for (compress in listOf(false, true)) {
            val raw = pdf(compress) { it.documentCatalog.openAction = PDActionJavaScript("app.alert(1)") }
            assertEquals(active, message(raw))
        }
    }

    @Test
    fun `S 없이 JS 열쇠만 적은 동작은 바이트 검사를 지나도 구조 검사가 막는다`() {
        val raw =
            pdf { doc ->
                val action = COSDictionary()
                action.setItem(COSName.JS, COSString("app.alert(1)"))
                doc.documentCatalog.cosObject.setItem(COSName.OPEN_ACTION, action)
            }
        // 바이트 검사는 짧은 이름을 찾지 않는다 — 두 검사를 함께 거는 이유
        assertDoesNotThrow { PdfScan.check(raw) }
        assertEquals(active, message(raw))
    }

    @Test
    fun `내장 파일이 든 문서를 막는다`() {
        val raw =
            pdf { doc ->
                val spec = PDComplexFileSpecification()
                spec.file = "a.exe"
                spec.embeddedFile = PDEmbeddedFile(doc, "MZ".byteInputStream())
                val tree = PDEmbeddedFilesNameTreeNode()
                tree.names = mapOf("a.exe" to spec)
                val names = PDDocumentNameDictionary(doc.documentCatalog)
                names.embeddedFiles = tree
                doc.documentCatalog.names = names
            }
        assertEquals(active, message(raw))
    }

    @Test
    fun `이름 트리 없이 FileAttachment 주석에 단 내장 파일도 막는다 — 스트림에 Type 이 없어도`() {
        val raw =
            pdf { doc ->
                val stream = PDEmbeddedFile(doc, "PK-fake-docm".byteInputStream())
                stream.cosObject.removeItem(COSName.TYPE)
                val spec = PDComplexFileSpecification()
                spec.file = "invoice.docm"
                spec.embeddedFile = stream
                val note = PDAnnotationFileAttachment()
                note.file = spec
                note.rectangle = PDRectangle(10f, 10f, 20f, 20f)
                doc.getPage(0).annotations = listOf(note)
            }
        // 내장 파일을 가리키는 이름(EmbeddedFile · EmbeddedFiles)이 하나도 없어 바이트 검사는 지난다
        assertDoesNotThrow { PdfScan.check(raw) }
        assertEquals(active, message(raw))
    }

    @Test
    fun `암호가 걸린 문서는 다시 저장하지 않는다 — 열람 암호가 없어도`() {
        val raw =
            pdf { doc ->
                val policy = StandardProtectionPolicy("owner-secret", "", AccessPermission())
                policy.encryptionKeyLength = 256
                doc.protect(policy)
            }
        assertEquals("암호가 걸린 PDF 를 읽을 수 없습니다.", message(raw))
    }

    @Test
    fun `다시 저장 — 개체 표 밖의 개체 · EOF 뒤 덧붙임은 사라지고, 쪽 수는 같으며, 결과물도 두 검사를 지난다`() {
        val original =
            pdf { doc ->
                doc.addPage(PDPage())
                doc.documentInformation.title = "KEEP-MARK"
            }
        // 뷰어마다 다르게 읽을 수 있는 자리 — 개체 표에 없는 개체와 %%EOF 뒤의 바이트
        val tricky = original + "\n99 0 obj\n(ORPHAN-MARK)\nendobj\nTAIL-MARK\n".toByteArray(Charsets.ISO_8859_1)
        val clean = PdfStructure.rewrite(tricky)
        val text = String(clean, Charsets.ISO_8859_1)
        assertFalse("ORPHAN-MARK" in text, "개체 표 밖의 개체가 남았다")
        assertFalse("TAIL-MARK" in text, "%%EOF 뒤의 바이트가 남았다")
        org.apache.pdfbox.Loader.loadPDF(clean).use { d ->
            assertEquals(2, d.numberOfPages)
            assertEquals("KEEP-MARK", d.documentInformation.title)
        }
        assertDoesNotThrow { PdfScan.check(clean) }
        assertDoesNotThrow { PdfStructure.check(clean) }
        // 검사에 걸리는 문서는 다시 저장하지 않고 거절한다
        assertThrows<ApiException> { PdfStructure.rewrite(pdf { it.documentCatalog.openAction = PDActionJavaScript("app.alert(1)") }) }
    }

    @Test
    fun `PDF 가 아니거나 깨진 문서는 읽을 수 없다고 거절한다`() {
        assertEquals("문서를 읽을 수 없습니다.", message("%PDF-1.7\n".toByteArray()))
        val raw = pdf()
        assertFalse(raw.isEmpty())
        assertEquals("문서를 읽을 수 없습니다.", message(raw.copyOf(20)))
    }
}
