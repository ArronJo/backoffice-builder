package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSObject
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdfwriter.compress.CompressParameters
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap

/**
 * PDF 능동 내용 검사의 둘째 단계 — Apache PDFBox 로 문서 구조를 읽어 검사한다 (docs/21. 파일 저장.md §4-2-1, 사용자 결정 2026-12-15).
 *
 * [PdfScan](바이트에서 이름 찾기)과 **둘 다** 통과해야 받는다. 어느 한쪽이 없을 때 다른 쪽으로 대신 도는 구조가 아니다.
 * - 이 검사는 해석기가 푸는 대로(압축 · 개체 묶음 · 모든 필터 · 16진 이름) 개체를 읽으므로 바이트 찾기를 비켜 가는 표기를 막는다.
 * - [PdfScan] 은 PDFBox 와 뷰어가 깨진 파일을 서로 다르게 읽는 틈(PDFBox 에는 안 보이고 뷰어에는 보이는 개체)을 막는다.
 *
 * 개체 표(xref — 손상되었으면 PDFBox 가 파일을 훑어 다시 만든 표)의 모든 개체와 trailer 를 따라가며 사전의 열쇠 · 이름 값을 본다.
 * 그림 바이트와 겹칠 일이 없으므로 짧은 열쇠 `/JS` · `/EF` 도 막는다. 평문은 메모리에서만 다룬다 (§3-4)
 *
 * [rewrite] 는 검사한 문서를 PDFBox 가 읽은 그대로 다시 저장한다 — 보관 · 내려받기는 이 결과물만 쓴다. 검사기와 뷰어가 같은 파일을
 * 다르게 읽는 틈(깨진 xref 복구 · 문자열 경계 · 개체 표에 없는 개체 · %%EOF 뒤 덧붙임)이 없어진다. 전자서명은 검증되지 않게 된다
 * (사용자 결정, 2026-12-15 — 그림을 다시 인코딩하는 것과 같은 방식, docs/21. 파일 저장.md §4-2-3)
 */
internal object PdfStructure {
    fun check(raw: ByteArray) {
        inspect(raw) { }
    }

    /** 검사한 뒤 다시 저장한 바이트 */
    fun rewrite(raw: ByteArray): ByteArray {
        var out = ByteArray(0)
        inspect(raw) { doc ->
            val buffer = ByteArrayOutputStream()
            doc.save(buffer, CompressParameters.DEFAULT_COMPRESSION)
            if (buffer.size() > AttachmentLimits.MAX_FILE_BYTES) throw ApiException(413, "TOO_LARGE", "문서를 다시 만들면 30MB 를 넘어 올릴 수 없습니다.", "INVALID")
            out = buffer.toByteArray()
        }
        return out
    }

    /**
     * 암호가 걸린 문서인가 — 암호 없이 열리는 문서(인쇄 · 편집만 막은 것)는 안을 검사하고, 암호를 알아야 열리는 문서는 검사하지 못한 채로 받는다
     * (docs/21. 파일 저장.md §4-2-4, 사용자 결정 2026-12-23)
     */
    fun checkLocked(raw: ByteArray): Boolean {
        val document = open(raw) ?: return true
        return document.use {
            it.isEncrypted.also { locked -> if (locked) walk(it, Walk(locked = true)) }
        }
    }

    /** 문서를 연다 — 암호를 알아야 열리면 null */
    private fun open(raw: ByteArray): PDDocument? =
        try {
            Loader.loadPDF(raw, "", null, null, IOUtils.createMemoryOnlyStreamCache())
        } catch (_: InvalidPasswordException) {
            null
        } catch (_: IOException) {
            throw unreadable()
        }

    private fun inspect(
        raw: ByteArray,
        after: (PDDocument) -> Unit,
    ) {
        val document = open(raw) ?: throw encrypted()
        document.use {
            if (it.isEncrypted || it.document.isEncrypted) throw encrypted()
            walk(it, Walk(), after)
        }
    }

    private fun walk(
        document: PDDocument,
        walk: Walk,
        after: (PDDocument) -> Unit = {},
    ) {
        val cos = document.document
        try {
            walk.visit(cos.trailer)
            for (key in cos.xrefTable.keys) walk.visit(cos.getObjectFromPool(key))
            after(document)
        } catch (e: ApiException) {
            throw e
        } catch (_: IOException) {
            throw unreadable()
        } catch (_: RuntimeException) {
            // 해석기 안의 예상 못 한 오류 — 안을 다 보지 못했으므로 받지 않는다
            throw unreadable()
        }
    }

    /** 개체 그래프를 한 번씩만 돈다 — 서로 가리키는 개체가 돌고 돌지 않게, 도는 양에 상한을 둔다 */
    private class Walk(
        private val locked: Boolean = false,
    ) {
        private val seen: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        private val todo = ArrayDeque<COSBase>()
        private var left = MAX_NODES

        fun visit(start: COSBase?) {
            push(start)
            while (todo.isNotEmpty()) {
                if (--left < 0) throw unreadable()
                when (val node = todo.pop()) {
                    is COSObject -> {
                        push(node.`object`)
                    }

                    is COSName -> {
                        name(node)
                    }

                    is COSArray -> {
                        for (i in 0 until node.size()) push(node.get(i))
                    }

                    // 스트림(COSStream)도 사전이다 — 사전 부분만 본다. 내용(그림 · 글자 그리기 명령)은 동작이 들 자리가 아니다
                    is COSDictionary -> {
                        for ((key, value) in node.entrySet()) {
                            name(key)
                            if (key.name == SHORT_SCRIPT || key.name == EMBEDDED_STREAMS) throw active()
                            push(value)
                        }
                    }
                }
            }
        }

        private fun push(node: COSBase?) {
            if (node != null && seen.add(node)) todo.push(node)
        }

        private fun name(n: COSName) {
            if (n.name == ENCRYPT && !locked) throw encrypted()
            if (n.name in PdfScan.ACTIVE) throw active()
        }
    }

    private fun encrypted() = ApiException.invalid("암호가 걸린 PDF 를 읽을 수 없습니다.")

    private fun active() = ApiException.invalid("스크립트 · 프로그램 실행 · 내장 파일이 든 PDF 는 올릴 수 없습니다.")

    private fun unreadable() = ApiException.invalid("문서를 읽을 수 없습니다.")

    private const val ENCRYPT = "Encrypt"

    /** 스크립트 동작의 본문 열쇠 — `/S /JavaScript` 없이 `/JS` 만 적어도 실행하는 뷰어가 있을 수 있다 */
    private const val SHORT_SCRIPT = "JS"

    /**
     * 파일 지정 사전의 내장 파일 열쇠 — 내장 파일은 어디에 달든(EmbeddedFiles 이름 트리 · FileAttachment 주석 · `/AF`) 이 열쇠로만 실린다.
     * 내장 파일 스트림의 `/Type /EmbeddedFile` 은 생략할 수 있어 이름만으로는 막지 못한다 (보안 스캔, 2026-12-18)
     */
    private const val EMBEDDED_STREAMS = "EF"

    /** 따라가는 개체 수의 상한 — 30MB 문서의 개체 수를 넉넉히 넘는다. 넘으면 다 보지 못한 것이라 거절한다 */
    private const val MAX_NODES = 5_000_000
}
