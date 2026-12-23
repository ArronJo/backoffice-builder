package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.net.URI

/**
 * 오피스 문서의 관계 파일(`.rels`) — 여는 것만으로 프로그램을 실행하거나 바깥 문서를 불러 실행하는 연결만 거절한다 (docs/21. 파일 저장.md §4-6-5).
 * 다른 엑셀 참조 · 외부 자료 연결 · 링크 · 그림은 업무 문서에 흔해 받는다 (사용자 결정, 2026-12-23)
 */
internal class OfficeRelations {
    /** 넣은 개체의 경로(소문자) */
    val objects = HashSet<String>()

    /** 엑셀이 다른 파일 · 프로그램에 연결하는 부품의 경로(소문자) — [DdeScan] 으로 본다 */
    val links = HashSet<String>()

    fun read(
        doc: Document,
        rels: String,
    ) {
        val nodes = doc.getElementsByTagNameNS("*", "Relationship")
        for (i in 0 until nodes.length) {
            val rel = nodes.item(i) as Element
            val type =
                rel
                    .getAttribute("Type")
                    .trim()
                    .lowercase()
                    .substringAfterLast('/')
            val target = rel.getAttribute("Target").trim()
            check(type, target.filterNot { it.isWhitespace() || it.isISOControl() })
            // 바깥을 가리키는 대상은 문서 안의 부품이 아니다
            val into =
                if (type in OBJECTS) {
                    objects
                } else if (type == "externallink") {
                    links
                } else {
                    continue
                }
            if (!rel.getAttribute("TargetMode").trim().equals("External", ignoreCase = true)) into += resolve(rels, target)
        }
    }

    private fun check(
        type: String,
        target: String,
    ) {
        if (type == "control" || "activex" in type) throw activeX()
        if (type == "afchunk") throw foreign()
        val remote = (type == "attachedtemplate" && !LOCAL.containsMatchIn(target)) || (type in LOADED && WEB.containsMatchIn(target))
        if (remote) throw ApiException.invalid("열 때 외부 주소의 서식 · 개체를 불러오는 문서는 올릴 수 없습니다.")
    }

    /** 관계의 대상 경로 — 관계 파일 `word/_rels/document.xml.rels` 는 `word/` 를 기준으로 적는다 */
    private fun resolve(
        rels: String,
        target: String,
    ): String =
        try {
            URI(null, null, "/" + rels.substringBeforeLast("_rels/"), null)
                .resolve(target)
                .path
                .removePrefix("/")
                .lowercase()
        } catch (_: IllegalArgumentException) {
            throw ApiException.invalid("문서를 읽을 수 없습니다.")
        }

    /** 엑셀의 연결 부품 — 다른 프로그램을 실행하는 DDE 연결을 거절한다. 다른 엑셀 파일 참조는 받는다 */
    class DdeScan : DefaultHandler() {
        override fun startElement(
            uri: String?,
            localName: String,
            qName: String?,
            attributes: Attributes,
        ) {
            if (localName == "ddeLink") throw ApiException.invalid("다른 프로그램을 실행하는 연결(DDE)이 있는 문서는 올릴 수 없습니다.")
        }
    }

    companion object {
        private val OBJECTS = setOf("oleobject", "package")

        /** 문서를 열 때 내용을 불러오는 관계 — 웹 주소면 거절한다. 파일 경로는 정상 문서에 있어 받는다 */
        private val LOADED = OBJECTS + setOf("frame", "subdocument")

        /** `file:` 이 아닌 주소. 드라이브(`C:`)는 한 글자라 걸리지 않는다 */
        private val WEB = Regex("^(?!file:)[a-z][a-z0-9+.-]+:", RegexOption.IGNORE_CASE)

        /** 이 PC 의 서식 파일 — 드라이브 경로이거나 주소 · 공유 폴더가 아닌 상대 경로 */
        private val LOCAL = Regex("^(file:///)?([a-z]:|(?![a-z][a-z0-9+.-]+:|[/\\\\]))", RegexOption.IGNORE_CASE)

        fun activeX() = ApiException.invalid("ActiveX 가 있는 문서는 올릴 수 없습니다.")

        fun foreign() = ApiException.invalid("다른 형식의 문서를 품은 문서는 올릴 수 없습니다.")
    }
}
