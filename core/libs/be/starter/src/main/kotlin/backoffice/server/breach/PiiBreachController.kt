package backoffice.server.breach

import backoffice.server.audit.AuditWriter
import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.notice.NoticeStore
import backoffice.server.pii.PiiScreen
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDateTime

/**
 * 개인정보 유출 공지 관리 — owner 이상 (사용자 결정, 2026-12-07). 바꿀 때마다 감사 로그 `PII_BREACH_CHANGE`.
 * 대상자 목록 · 상세는 개인정보 화면이라 원문 보기 1회 권한을 받는다 (`@PiiScreen`, docs/07. 개인정보 처리.md §4).
 * 법 조항은 [PiiBreachStore] 머리 주석.
 */
@RestController
@RequestMapping("/api/pii-breach")
class PiiBreachController(
    private val store: PiiBreachStore,
    private val subjects: PiiBreachSubjects,
) {
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/list")
    fun list(
        @RequestBody q: BreachList,
    ): Page<BreachRow> {
        Page.check(q.page, q.size)
        return store.page(q)
    }

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/detail")
    fun detail(
        @RequestBody k: BreachKey,
    ): BreachDetail = store.find(k.number) ?: Business.notFound()

    /** 게시한 뒤 고친 공지의 고치기 전 내용들 — 무엇을 언제 어떻게 알렸는지 되짚는다 */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/history")
    fun history(
        @RequestBody k: BreachKey,
    ): List<BreachHistoryRow> {
        store.find(k.number) ?: Business.notFound()
        return store.history(k.number)
    }

    /** 임시저장 · 게시한 공지의 내용 고침 — 추가로 확인된 내용은 확인되는 즉시 알린다 (시행령 제39조②). 내린 공지는 고칠 수 없다 */
    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/save")
    fun save(
        @RequestBody body: BreachSave,
        req: HttpServletRequest,
    ): BreachDetail {
        val ctx = RequestContext.of(req)
        val existing = body.number?.takeIf { it.isNotBlank() }?.let { store.find(it) ?: Business.notFound() }
        if (existing?.status == PiiBreachStore.TAKEN_DOWN) throw ApiException.invalid("내린 공지는 고칠 수 없습니다.")
        val d = draft(body, existing)
        if (existing?.status == PiiBreachStore.PUBLISHED) requireComplete(d)
        val changed = existing?.let { changes(it, d) }.orEmpty()
        val number =
            if (existing == null) {
                store.insert(d, ctx.actor)
            } else {
                if (existing.status == PiiBreachStore.PUBLISHED && changed.isNotEmpty()) store.keepHistory(existing.number, ctx.actor)
                store.update(existing.number, d, ctx.actor)
                existing.number
            }
        ctx.requestBody = audit("SAVE", number, d.title, d.kind, d.postStart, d.postEnd) +
            mapOf("postDays" to d.postDays.toString(), "lookupOn" to d.lookupOn.toString(), "lookupUrl" to d.lookupUrl) + changed
        return store.find(number)!!
    }

    /** 게시 — 법정 항목이 모두 있어야 한다. 시작은 지금보다 앞일 수 없고, 종료는 시작 + 게시 일수(30 이상)다 (시행령 제39조③) */
    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/publish")
    fun publish(
        @RequestBody k: BreachKey,
        req: HttpServletRequest,
    ): BreachDetail {
        val ctx = RequestContext.of(req)
        val b = store.find(k.number) ?: Business.notFound()
        if (b.status != PiiBreachStore.DRAFT) throw ApiException.invalid("이미 게시한 공지입니다.")
        requireComplete(draft(asSave(b), null))
        val now = NoticeStore.nowMinute()
        val start = b.postStart?.takeIf { it > now } ?: now
        val end = PiiBreachStore.plusDays(start, b.postDays.toLong())
        store.publish(b.number, start, end, ctx.actor)
        ctx.requestBody = audit("PUBLISH", b.number, b.title, b.kind, start, end) + ("postDays" to b.postDays.toString())
        return store.find(b.number)!!
    }

    /** 내림 — 게시 시작부터 30일이 지나야 한다. 내린 공지는 서비스 목록에서 빠지지만 본인 조회에는 남는다 */
    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/take-down")
    fun takeDown(
        @RequestBody k: BreachKey,
        req: HttpServletRequest,
    ): BreachDetail {
        val ctx = RequestContext.of(req)
        val b = store.find(k.number) ?: Business.notFound()
        if (b.status != PiiBreachStore.PUBLISHED) throw ApiException.invalid("게시 중인 공지가 아닙니다.")
        val from = b.takeDownFrom ?: throw ApiException.invalid("게시 시작 일시가 없습니다.")
        if (NoticeStore.nowMinute() < from) throw ApiException.invalid("게시 시작부터 30일이 지나야 내릴 수 있습니다.")
        store.takeDown(b.number, ctx.actor)
        ctx.requestBody = audit("TAKE_DOWN", b.number, b.title, b.kind, b.postStart, b.postEnd)
        return store.find(b.number)!!
    }

    /** 삭제 — 임시저장만. 게시한 공지는 통지 · 게시 이행의 기록이라 지우지 않는다 */
    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/delete")
    fun delete(
        @RequestBody k: BreachKey,
        req: HttpServletRequest,
    ): BreachKey {
        val ctx = RequestContext.of(req)
        val b = store.find(k.number) ?: Business.notFound()
        if (b.status != PiiBreachStore.DRAFT) throw ApiException.invalid("게시한 공지는 삭제할 수 없습니다.")
        store.delete(b.number)
        ctx.requestBody = audit("DELETE", b.number, b.title, b.kind, null, null) + ("subjects" to b.subjects.toString())
        return k
    }

    @PiiScreen(PiiBreachStore.SCREEN)
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/subject/list")
    fun subjectList(
        @RequestBody q: SubjectList,
    ): Page<SubjectRow> {
        Page.check(q.page, q.size)
        store.find(q.number) ?: Business.notFound()
        return subjects.page(q)
    }

    @PiiScreen(PiiBreachStore.SCREEN)
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/subject/detail")
    fun subjectDetail(
        @RequestBody k: SubjectKey,
    ): SubjectDetail {
        val id = k.id.toLongOrNull() ?: Business.notFound()
        val b = subjects.breachOf(id)?.let(store::find) ?: Business.notFound()
        return subjects.find(id, b) ?: Business.notFound()
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/subject/add")
    fun subjectAdd(
        @RequestBody body: SubjectAdd,
        req: HttpServletRequest,
    ): SubjectImportResult {
        val ctx = RequestContext.of(req)
        val b = openForRoster(body.number)
        val r = subjects.insert(b.number, listOf(PiiBreachSubjects.clean(body.subject, b.items, null)), ctx.actor)
        if (r.added == 0) throw ApiException.invalid("이미 등록된 회원번호입니다.")
        ctx.requestBody = linkedMapOf("op" to "SUBJECT_ADD", "number" to b.number, "added" to r.added.toString())
        return r
    }

    /** 명단 파일 — 화면이 CSV 를 읽어 [PiiBreachSubjects.MAX_IMPORT] 명씩 나눠 보낸다. 파일 자체는 서버에 남지 않는다. 한 줄이라도 틀리면 그 묶음은 넣지 않는다 */
    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/subject/import")
    fun subjectImport(
        @RequestBody body: SubjectImport,
        req: HttpServletRequest,
    ): SubjectImportResult {
        val ctx = RequestContext.of(req)
        val b = openForRoster(body.number)
        if (body.rows.isEmpty()) throw ApiException.invalid("넣을 대상자가 없습니다.")
        if (body.rows.size > PiiBreachSubjects.MAX_IMPORT) throw ApiException.invalid("한 번에 ${PiiBreachSubjects.MAX_IMPORT}명까지 보낼 수 있습니다.")
        val first = body.firstLine.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val clean = body.rows.mapIndexed { i, s -> PiiBreachSubjects.clean(s, b.items, first + i) }
        val r = subjects.insert(b.number, clean, ctx.actor)
        // 명단 전체를 감사 줄에 싣지 않는다 — 건수만
        ctx.requestBody =
            linkedMapOf("op" to "SUBJECT_IMPORT", "number" to b.number, "rows" to body.rows.size.toString(), "added" to r.added.toString(), "duplicated" to r.duplicated.toString())
        return r
    }

    /** 통지 기록 — 실제 발송은 하지 않는다. 방법 · 결과 · 일시를 사람이 적는다. 고치면 앞 기록은 감사 로그에 남는다 */
    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/subject/notify")
    fun subjectNotify(
        @RequestBody body: SubjectNotify,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val b = store.find(body.number) ?: Business.notFound()
        if (b.status == PiiBreachStore.DRAFT) throw ApiException.invalid("게시한 뒤에 통지를 기록할 수 있습니다.")
        if (body.method !in METHODS) throw ApiException.invalid("통지 방법을 고르세요.")
        if (body.result !in RESULTS) throw ApiException.invalid("통지 결과를 고르세요.")
        if (body.ids.isEmpty() || body.ids.size > PiiBreachSubjects.MAX_IMPORT) throw ApiException.invalid("대상자를 1 ~ ${PiiBreachSubjects.MAX_IMPORT}명 고르세요.")
        if ((body.memo?.length ?: 0) > MAX_MEMO) throw ApiException.invalid("메모는 ${MAX_MEMO}자까지입니다.")
        val ids = body.ids.map { it.toLongOrNull() ?: throw ApiException.invalid("대상자 번호가 올바르지 않습니다.") }.distinct()
        val at = notifiedAt(body.notifiedAt, b.knownAt)
        val n = subjects.notify(b.number, ids, body, at, ctx.actor)
        if (n != ids.size) throw ApiException.invalid("이 공지의 대상자가 아닌 번호가 있습니다.")
        ctx.requestBody =
            linkedMapOf("op" to "SUBJECT_NOTIFY", "number" to b.number, "ids" to ids.joinToString(","), "method" to body.method, "result" to body.result, "notifiedAt" to at)
        return mapOf("updated" to n.toString())
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION)
    @PostMapping("/subject/delete")
    fun subjectDelete(
        @RequestBody k: SubjectKey,
        req: HttpServletRequest,
    ): SubjectKey {
        val ctx = RequestContext.of(req)
        val id = k.id.toLongOrNull() ?: Business.notFound()
        val number = subjects.breachOf(id) ?: Business.notFound()
        openForRoster(number)
        if (subjects.delete(id, number) != 1) throw ApiException.invalid("통지를 기록한 대상자는 삭제할 수 없습니다.")
        ctx.requestBody = linkedMapOf("op" to "SUBJECT_DELETE", "number" to number, "id" to k.id)
        return k
    }

    /** 통지 일시 — 비우면 지금. 지금보다 뒤일 수 없고, 알기 전에 통지할 수도 없다(통지 기한을 지킨 것처럼 앞선 일시를 적지 못하게) */
    private fun notifiedAt(
        v: String?,
        knownAt: String?,
    ): String {
        val now = NoticeStore.nowMinute()
        val at = minute(v, "통지 일시") ?: now
        if (at > now) throw ApiException.invalid("통지 일시는 지금보다 뒤일 수 없습니다.")
        if (knownAt != null && at < knownAt) throw ApiException.invalid("통지 일시는 유출을 안 일시보다 앞일 수 없습니다.")
        return at
    }

    /** 명단을 고칠 수 있는 공지 — 내린 공지는 닫힌다 */
    private fun openForRoster(number: String): BreachDetail {
        val b = store.find(number) ?: Business.notFound()
        if (b.status == PiiBreachStore.TAKEN_DOWN) throw ApiException.invalid("내린 공지의 명단은 고칠 수 없습니다.")
        if (b.kind == "CLEARED") throw ApiException.invalid("유출 아님 확인 공지에는 대상자를 두지 않습니다.")
        if (b.items.isEmpty()) throw ApiException.invalid("공지의 유출 항목을 먼저 저장하세요.")
        return b
    }

    /** 임시저장이어도 대상자를 넣은 뒤에는 게시한 공지와 같다 — 항목을 빼거나 "유출 아님" 으로 바꿔 게시하면 본인 조회가 공지에 없는 항목을 알린다 */
    private fun keepRoster(
        existing: BreachDetail,
        kind: String,
        items: List<String>,
    ) {
        if (existing.subjects == 0) return
        if (!items.containsAll(existing.items)) throw ApiException.invalid("대상자를 넣은 공지의 유출 항목은 뺄 수 없습니다. 더하기만 됩니다.")
        if (kind == "CLEARED") throw ApiException.invalid("대상자를 넣은 공지는 유출 아님 확인으로 바꿀 수 없습니다. 대상자를 먼저 지우세요.")
    }

    /**
     * 고치며 바뀐 칸 — 감사 로그에 싣는다. 짧은 칸은 바뀌기 전 값을, 본문 칸은 앞뒤 SHA-384 를 남긴다(2026-12-17 전 이력은 SHA-256)(본문은 감사 로그에 싣지 않는다).
     * 게시한 공지의 바뀌기 전 본문은 [PiiBreachStore.keepHistory] 가 이력 표에 둔다
     */
    private fun changes(
        old: BreachDetail,
        d: PiiBreachStore.Draft,
    ): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        val names = mutableListOf<String>()

        fun sha(text: String): String =
            backoffice.crypto.Digests
                .sha384(text.toByteArray(Charsets.UTF_8))
                .toHexString()

        fun short(
            name: String,
            before: String?,
            after: String?,
        ) {
            if (before == after) return
            names += name
            out["prev" + name.replaceFirstChar(Char::uppercase)] = before
        }

        fun doc(
            name: String,
            before: String,
            after: String,
        ) {
            if (before == after) return
            names += name
            // 해시는 개인정보 패턴 검사를 거치지 않게 — 숫자가 이어진 자리가 전화번호로 보여 가려진다
            out[name + "Sha384"] = AuditWriter.Verbatim(sha(before) + ">" + sha(after))
        }
        short("kind", old.kind, d.kind)
        short("title", old.title, d.title)
        short("items", old.items.joinToString(","), d.items.joinToString(","))
        short("knownAt", old.knownAt, d.knownAt)
        short("postStart", old.postStart, d.postStart)
        short("postDays", old.postDays.toString(), d.postDays.toString())
        short("lookupOn", old.lookupOn.toString(), d.lookupOn.toString())
        short("lookupLabel", old.lookupLabel, d.lookupLabel)
        short("lookupUrl", old.lookupUrl, d.lookupUrl)
        doc("occurred", old.occurred, d.occurred)
        doc("selfHelp", old.selfHelp, d.selfHelp)
        doc("response", old.response, d.response)
        doc("contact", old.contact, d.contact)
        doc("rights", old.rights, d.rights)
        doc("extra", old.extra, d.extra)
        if (names.isEmpty()) return emptyMap()
        return linkedMapOf<String, Any?>("changed" to names.joinToString(",")) + out
    }

    private fun draft(
        body: BreachSave,
        existing: BreachDetail?,
    ): PiiBreachStore.Draft {
        if (body.kind !in PiiBreachStore.KINDS) throw ApiException.invalid("종류를 고르세요.")
        if (existing?.status == PiiBreachStore.PUBLISHED && body.kind != existing.kind) throw ApiException.invalid("게시한 공지의 종류는 바꿀 수 없습니다.")
        val title = body.title.trim()
        if (!backoffice.server.web.Visible
                .has(title) || title.length > MAX_TITLE
        ) {
            throw ApiException.invalid("제목을 입력하세요. ${MAX_TITLE}자까지입니다.")
        }
        val items =
            body.items
                .map(String::trim)
                .filter {
                    backoffice.server.web.Visible
                        .has(it)
                }.distinct()
        if (items.size > MAX_ITEMS || items.any { it.length > MAX_ITEM || ',' in it }) throw ApiException.invalid("유출 항목은 ${MAX_ITEMS}개, 항목마다 ${MAX_ITEM}자까지입니다. 쉼표는 쓸 수 없습니다.")
        // 게시한 공지에서 항목을 빼면 대상자의 항목이 공지 밖으로 나간다 — 더하기만 된다
        if (existing?.status == PiiBreachStore.PUBLISHED && !items.containsAll(existing.items)) throw ApiException.invalid("게시한 공지의 유출 항목은 뺄 수 없습니다. 더하기만 됩니다.")
        if (existing != null) keepRoster(existing, body.kind, items)
        val knownAt = minute(body.knownAt, "유출을 안 일시")
        if (knownAt != null && knownAt > NoticeStore.nowMinute()) throw ApiException.invalid("유출을 안 일시는 지금보다 뒤일 수 없습니다.")
        // 이미 적은 통지 일시보다 뒤로 옮기면 "알기 전에 통지한" 기록이 된다
        if (existing != null && knownAt != null && knownAt != existing.knownAt) {
            val first = subjects.firstNotifiedAt(existing.number)
            if (first != null && knownAt > first) throw ApiException.invalid("유출을 안 일시는 이미 기록한 통지 일시($first)보다 뒤일 수 없습니다.")
        }
        val start =
            if (existing?.status == PiiBreachStore.PUBLISHED) existing.postStart else minute(body.postStart, "게시 시작 일시")
        val days =
            body.postDays
                .trim()
                .toLongOrNull()
                ?.takeIf { it in PiiBreachStore.MIN_POST_DAYS..PiiBreachStore.MAX_POST_DAYS }
                ?: throw ApiException.invalid("게시 일수는 ${PiiBreachStore.MIN_POST_DAYS} ~ ${PiiBreachStore.MAX_POST_DAYS}일입니다 (시행령 제39조③ 30일 이상).")
        // 종료는 시작이 정해져 있을 때만 미리 계산한다 — 비어 있으면 게시하는 순간 정한다
        val end = start?.let { PiiBreachStore.plusDays(it, days) }
        return PiiBreachStore.Draft(
            kind = body.kind,
            title = title,
            items = items,
            occurred = PiiBreachStore.cleanDoc(body.occurred).text,
            selfHelp = PiiBreachStore.cleanDoc(body.selfHelp).text,
            response = PiiBreachStore.cleanDoc(body.response).text,
            contact = PiiBreachStore.cleanDoc(body.contact).text,
            rights = PiiBreachStore.cleanDoc(body.rights).text,
            extra = PiiBreachStore.cleanDoc(body.extra).text,
            knownAt = knownAt,
            postStart = start,
            postEnd = end,
            postDays = days.toInt(),
            lookupOn = body.lookupOn,
            lookupLabel =
                if (body.lookupOn) {
                    lookupLabel(body.lookupLabel)
                } else {
                    body.lookupLabel
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let(::lookupLabel)
                },
            lookupUrl =
                if (body.lookupOn) {
                    lookupUrl(body.lookupUrl)
                } else {
                    body.lookupUrl
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let(::lookupUrl)
                },
        )
    }

    /** 게시 전 확인 — 종류마다 빠지면 안 되는 칸 (법 제34조① · 시행령 제39조의2② · 제39조의3③) */
    private fun requireComplete(d: PiiBreachStore.Draft) {
        fun has(doc: String) = PiiBreachStore.cleanDoc(doc).hasContent
        val missing = mutableListOf<String>()
        if (d.kind != "CLEARED") {
            if (d.items.isEmpty()) missing += "유출 항목"
            if (!has(d.occurred)) missing += "시점과 경위"
            if (!has(d.selfHelp)) missing += "피해 최소화 방법"
            if (!has(d.response)) missing += "대응조치 및 구제절차"
            if (!has(d.contact)) missing += "담당부서 및 연락처"
            if (d.knownAt == null) missing += "유출을 안 일시"
        }
        if (d.kind == "LEAK" && !has(d.rights)) missing += "법적 권리와 행사 방법"
        if (d.kind == "CLEARED" && !has(d.extra)) missing += "안내 내용"
        if (missing.isNotEmpty()) throw ApiException.invalid("게시하려면 다음을 채우세요: ${missing.joinToString(", ")}")
    }

    private fun lookupLabel(v: String?): String {
        val text = v?.trim()?.takeIf { it.isNotEmpty() } ?: PiiBreachStore.DEFAULT_LOOKUP_LABEL
        if (text.length > MAX_LOOKUP_LABEL || text.any(Char::isISOControl)) throw ApiException.invalid("조회 버튼 문구는 ${MAX_LOOKUP_LABEL}자까지입니다.")
        return text
    }

    /**
     * 조회 화면 주소 — https 주소이거나 / 로 시작하는 서비스 안 경로만 받는다.
     * javascript: · data: 같은 주소로 공지문 안 버튼이 스크립트를 실행하지 못하게 한다 (docs/22. 공지사항.md §4-4 와 같은 기준)
     */
    private fun lookupUrl(v: String?): String {
        val text = v?.trim()?.takeIf { it.isNotEmpty() } ?: throw ApiException.invalid("본인 조회 버튼을 켜면 조회 화면 주소를 입력해야 합니다.")
        val ok =
            text.length <= MAX_LOOKUP_URL &&
                text.none { it.isWhitespace() || it.isISOControl() || it == '"' || it == '<' || it == '>' || it == '\\' } &&
                (
                    (text.startsWith("/") && !text.startsWith("//")) ||
                        runCatching { java.net.URI(text) }.getOrNull()?.let { it.scheme == "https" && !it.host.isNullOrEmpty() && it.userInfo == null } == true
                )
        if (!ok) throw ApiException.invalid("조회 화면 주소는 https:// 로 시작하는 주소나 / 로 시작하는 경로만 쓸 수 있습니다.")
        return text
    }

    private fun minute(
        v: String?,
        label: String,
    ): String? {
        val text = v?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        NoticeStore.parseMinute(text) ?: throw ApiException.invalid("$label: 형식이 맞지 않습니다.")
        return text
    }

    private fun asSave(b: BreachDetail) =
        BreachSave(
            b.number,
            b.kind,
            b.title,
            b.items,
            b.occurred,
            b.selfHelp,
            b.response,
            b.contact,
            b.rights,
            b.extra,
            b.knownAt,
            b.postStart,
            b.postDays.toString(),
            b.lookupOn,
            b.lookupLabel,
            b.lookupUrl,
        )

    private fun audit(
        op: String,
        number: String,
        title: String,
        kind: String,
        start: String?,
        end: String?,
    ): Map<String, String?> = linkedMapOf("op" to op, "number" to number, "title" to title, "kind" to kind, "postStart" to start, "postEnd" to end)

    companion object {
        const val ACTION = "PII_BREACH_CHANGE"
        val METHODS = setOf("SMS", "EMAIL", "POST", "PHONE", "POSTING")
        val RESULTS = setOf("DONE", "FAILED")
        private const val MAX_TITLE = 100
        private const val MAX_ITEMS = 30
        private const val MAX_ITEM = 30
        private const val MAX_MEMO = 200
        private const val MAX_LOOKUP_LABEL = 30
        private const val MAX_LOOKUP_URL = 500
    }
}
