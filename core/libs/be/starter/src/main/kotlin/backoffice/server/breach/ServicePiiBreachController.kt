package backoffice.server.breach

import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.business.Business
import backoffice.server.notice.RichDoc
import backoffice.server.service.ServiceAuth
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class ServiceBreachPage(
    val page: Int = 1,
    val size: Int = 10,
)

data class ServiceBreachRow(
    val number: String,
    val kind: String,
    val title: String,
    val postStart: String?,
    val updatedAt: String,
)

/** 법정 항목 한 칸 — [doc] 는 허용 목록으로 다시 만든 에디터 문서, [text] 는 그 글자만 */
data class ServiceBreachSection(
    val key: String,
    val label: String,
    val doc: String?,
    val text: String,
)

/** 공지문 안의 본인 조회 버튼 — 서비스 화면이 이 문구로 버튼을 그리고 [url] 로 보낸다 */
data class ServiceBreachLookup(
    val label: String,
    val url: String,
)

data class ServiceBreachDetail(
    val number: String,
    val kind: String,
    val title: String,
    val sections: List<ServiceBreachSection>,
    /** 꺼져 있으면 null */
    val lookup: ServiceBreachLookup?,
    val postStart: String?,
    val updatedAt: String,
)

data class ServiceLookup(
    @Pii(PiiType.CUSTOMER_ID) val memberNo: String = "",
)

data class ServiceLookupRow(
    val number: String,
    val kind: String,
    val title: String,
    /** 이 사람에게서 유출(가능성)된 항목 */
    val items: List<String>,
    /** 지금 서비스에 게시 중인가 — 아니면 상세는 볼 수 없다 */
    val posting: Boolean,
    val notifyMethod: String?,
    val notifiedAt: String?,
)

data class ServiceLookupResult(
    val found: Boolean,
    val items: List<ServiceLookupRow>,
)

/**
 * 서비스 서버 간 API — 서비스 서버가 이용자 본인 확인을 끝낸 뒤 부른다. 인증은 서명 ([ServiceAuth]).
 * - 목록 · 상세: 지금 게시 중인 공지 (시행령 제39조③ 의 홈페이지 게시)
 * - 본인 조회: 회원번호로 그 사람이 든 공지와 항목 (사용자 결정, 2026-12-07)
 * 서비스 차단 중에는 `/api/service/` 아래 전부와 함께 막힌다 (docs/22. 공지사항.md §5-2).
 */
@RestController
@RequestMapping("/api/service/pii-breach")
class ServicePiiBreachController(
    private val store: PiiBreachStore,
    private val subjects: PiiBreachSubjects,
    private val service: ServiceAuth,
) {
    @BackofficeApi(service = true)
    @PostMapping("/list")
    fun list(
        @RequestBody q: ServiceBreachPage,
    ): Page<ServiceBreachRow> {
        Page.check(q.page, q.size)
        val p = store.posting(q.page, q.size)
        return Page(p.items.map { ServiceBreachRow(it.number, it.kind, it.title, it.postStart, it.updatedAt) }, p.page, p.size, p.total)
    }

    @BackofficeApi(service = true)
    @PostMapping("/detail")
    fun detail(
        @RequestBody k: BreachKey,
    ): ServiceBreachDetail {
        val b = store.find(k.number)?.takeIf { it.state == BreachState.POSTING } ?: Business.notFound()
        val lookup = if (b.lookupOn && b.lookupUrl != null) ServiceBreachLookup(b.lookupLabel ?: PiiBreachStore.DEFAULT_LOOKUP_LABEL, b.lookupUrl) else null
        return ServiceBreachDetail(b.number, b.kind, b.title, sections(b), lookup, b.postStart, b.updatedAt)
    }

    @BackofficeApi(service = true, action = "PII_BREACH_LOOKUP")
    @PostMapping("/lookup")
    fun lookup(
        @RequestBody body: ServiceLookup,
        req: HttpServletRequest,
    ): ServiceLookupResult {
        val member = body.memberNo.trim()
        if (member.isEmpty() || member.length > MAX_MEMBER_NO) throw ApiException.invalid("회원번호를 확인하세요.")
        val index = service.memberIndex(member) ?: throw ApiException(503, "SERVICE_KEY_MISSING", "서비스 연동 키가 없습니다.", "ERROR")
        val rows =
            subjects.lookup(index).mapNotNull { (number, s) ->
                store.find(number)?.let { b -> ServiceLookupRow(b.number, b.kind, b.title, s.items, b.state == BreachState.POSTING, s.notifyMethod, s.notifiedAt) }
            }
        RequestContext.of(req).requestBody = body
        return ServiceLookupResult(rows.isNotEmpty(), rows)
    }

    private fun sections(b: BreachDetail): List<ServiceBreachSection> {
        fun doc(
            key: String,
            label: String,
            raw: String,
        ): ServiceBreachSection? {
            val c = PiiBreachStore.cleanDoc(raw)
            return if (c.hasContent) ServiceBreachSection(key, label, c.text, RichDoc.plain(c.text)) else null
        }
        val list = mutableListOf<ServiceBreachSection?>()
        if (b.items.isNotEmpty()) list += ServiceBreachSection("items", LABELS.getValue("items"), null, b.items.joinToString(", "))
        list += doc("occurred", LABELS.getValue("occurred"), b.occurred)
        list += doc("selfHelp", LABELS.getValue("selfHelp"), b.selfHelp)
        list += doc("response", LABELS.getValue("response"), b.response)
        list += doc("contact", LABELS.getValue("contact"), b.contact)
        list += doc("rights", LABELS.getValue("rights"), b.rights)
        list += doc("extra", LABELS.getValue("extra"), b.extra)
        // 시행령 제39조의2②4호 — 유출 여부가 확정되면 추가로 알린다는 사실
        if (b.kind == "POSSIBLE") list += ServiceBreachSection("followUp", "추가 통지", null, FOLLOW_UP)
        return list.filterNotNull()
    }

    companion object {
        private const val MAX_MEMBER_NO = 50

        /** 칸 이름 — 법 제34조① 각 호의 표현을 줄여 쓴다 */
        val LABELS =
            mapOf(
                "items" to "유출된 개인정보 항목",
                "occurred" to "유출된 시점과 그 경위",
                "selfHelp" to "피해를 최소화하기 위해 할 수 있는 방법",
                "response" to "대응조치 및 피해 구제절차",
                "contact" to "피해 신고 · 상담 담당부서 및 연락처",
                "rights" to "손해배상 · 분쟁조정 등 법적 권리와 행사 방법",
                "extra" to "그 밖의 안내",
            )
        const val FOLLOW_UP = "유출 여부가 확정되면 다시 알려 드립니다."
    }
}
