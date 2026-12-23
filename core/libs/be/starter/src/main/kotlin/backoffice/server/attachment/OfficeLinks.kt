package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.w3c.dom.Element
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * 오피스 문서의 클릭하는 링크 (docs/21. 파일 저장.md §4-6-5) — 웹 · 메일 주소만 받는다. 사람이 눌러야 열리고 문서를 여는 것만으로는 접속하지 않는다.
 * 관계의 종류를 링크라고 적고 그림 · 개체가 그 관계를 부르게 할 수 있어, 관계를 쓰는 부품에서 클릭하는 자리에만 쓰였는지도 본다
 */
internal object OfficeLinks {
    private val TYPES =
        setOf(
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink",
            "http://purl.oclc.org/ooxml/officeDocument/relationships/hyperlink",
        )
    private val TARGET = Regex("(?i)(https?://|mailto:)[^\\p{Cntrl}\\\\]+")

    fun isWeb(rel: Element) = rel.getAttribute("Type") in TYPES && TARGET.matches(rel.getAttribute("Target"))

    /** 관계 파일(소문자 경로)을 쓰는 부품의 경로 — `word/_rels/document.xml.rels` → `word/document.xml` */
    fun partOf(rels: String) = rels.substringBeforeLast("_rels/") + rels.substringAfterLast("/").removeSuffix(".rels")

    /** 링크 관계의 번호([ids])를 클릭하는 자리(`hyperlink` · `hlinkClick` · 그림 출처 `picAttrSrcUrl` 의 `r:id`) 밖에서 부르면 거절한다. 마우스를 올리면 열리는 링크도 거절한다 */
    class Scan(
        private val ids: Set<String>,
    ) : DefaultHandler() {
        override fun startElement(
            uri: String,
            name: String,
            qName: String,
            attrs: Attributes,
        ) {
            for (i in 0 until attrs.length) {
                if (attrs.getValue(i).trim() !in ids) continue
                val click = name in CLICKS && attrs.getLocalName(i) == "id" && attrs.getURI(i).endsWith("/relationships")
                if (!click) throw external()
            }
        }
    }

    fun external() = ApiException.invalid("외부 주소로 연결되는 문서는 올릴 수 없습니다. 본문의 웹 · 메일 링크는 받습니다.")

    /** `picAttrSrcUrl` 은 온라인 그림의 출처 표시다 — 그림을 불러오는 자리가 아니다 */
    private val CLICKS = setOf("hyperlink", "hlinkClick", "picAttrSrcUrl")
}
