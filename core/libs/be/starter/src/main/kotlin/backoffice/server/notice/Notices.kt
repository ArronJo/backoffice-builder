package backoffice.server.notice

import backoffice.crypto.Digests
import backoffice.server.attachment.AttachmentDownload
import backoffice.server.attachment.AttachmentKey
import backoffice.server.attachment.AttachmentRef
import backoffice.server.attachment.AttachmentRow
import backoffice.server.attachment.Attachments
import backoffice.server.auth.MinRole
import backoffice.server.auth.Role
import backoffice.server.business.Business
import backoffice.server.db.DbTime
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Menu
import backoffice.server.web.MenuCatalog
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

data class NoticeListRequest(
    val kind: String? = null,
    val q: String? = null,
    val page: Int = 1,
    val size: Int = 10,
)

data class NoticeRow(
    val number: String,
    val kind: String,
    val status: String,
    val title: String,
    val popup: String,
    val channels: String,
    val updatedAt: String,
    val updatedBy: String,
    val listed: String,
    val popupStart: String?,
    val popupEnd: String?,
    /** 지금 팝업 상태 — OFF · WAITING(기간 전) · ACTIVE · ENDED(기간 끝) */
    val popupState: String,
)

data class NoticeDetail(
    val number: String,
    val kind: String,
    val status: String,
    val title: String,
    val content: String,
    val popup: String,
    val channels: String,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val listed: String,
    val popupStart: String?,
    val popupEnd: String?,
)

data class NoticeSave(
    val number: String? = null,
    val kind: String = "NORMAL",
    val status: String = "DRAFT",
    val title: String = "",
    val content: String = "",
    val popup: String = "SHOW",
    val channels: String = "ALL",
    val listed: String = "SHOW",
    val popupStart: String? = null,
    val popupEnd: String? = null,
) {
    /** 빈 칸은 기간 제한 없음 */
    fun normalized() = copy(popupStart = popupStart?.trim()?.takeIf { it.isNotEmpty() }, popupEnd = popupEnd?.trim()?.takeIf { it.isNotEmpty() })
}

data class NoticeKey(
    val number: String = "",
)

data class NoticeClose(
    val number: String = "",
    val hideToday: Boolean = false,
)

data class NoticePopup(
    val number: String,
    val kind: String,
    val title: String,
    val content: String,
)

/** 왼쪽 메뉴의 서비스 공지 · 서비스 차단공지. 상단의 BO 공지는 화면 틀이 넣는다 */
@Component
class NoticeMenus : MenuCatalog {
    override fun menus(): List<Menu> =
        listOf(
            Menu(
                "service-notice",
                "서비스 공지사항",
                1,
                mapOf(
                    "list" to Menu.Feature(MinRole.USER, false),
                    "detail" to Menu.Feature(MinRole.USER, false),
                    "create" to Menu.Feature(MinRole.OWNER, false),
                    "update" to Menu.Feature(MinRole.OWNER, false),
                    "delete" to Menu.Feature(MinRole.OWNER, false),
                ),
            ),
            Menu("service-block", "서비스 차단공지", 2, mapOf("update" to Menu.Feature(MinRole.PRIMARY_OWNER, false))),
        )
}

@Component
class NoticeStore(
    private val jdbc: JdbcClient,
    private val numbers: backoffice.server.business.BusinessNumbers,
) {
    private val columns =
        "number, kind, status, title, content, popup, channels, created_at, created_by, updated_at, updated_by, listed, popup_start, popup_end"

    fun find(
        audience: String,
        number: String,
    ): NoticeDetail? =
        jdbc
            .sql("SELECT $columns FROM bo_notice WHERE audience = ? AND number = ?")
            .params(audience, number)
            .query { rs, _ -> detail(rs) }
            .optional()
            .orElse(null)

    fun page(
        audience: String,
        q: NoticeListRequest,
        writer: Boolean,
        channel: String?,
    ): Page<NoticeRow> {
        val where = mutableListOf("audience = ?")
        val params = mutableListOf<Any>(audience)
        if (!writer) where += "status = 'PUBLISHED' AND listed = 'SHOW'"
        if (channel != null) {
            where += "(',' || channels || ',' LIKE '%,ALL,%' OR ',' || channels || ',' LIKE ?)"
            params += "%,$channel,%"
        }
        q.kind?.takeIf { it in KINDS }?.let {
            where += "kind = ?"
            params += it
        }
        q.q?.trim()?.takeIf { it.isNotEmpty() }?.let {
            where += "title LIKE ? ESCAPE '\\'"
            params += "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        }
        val clause = where.joinToString(" AND ")
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_notice WHERE $clause")
                .params(params)
                .query(Long::class.java)
                .single()
        val page = q.page.coerceAtLeast(1)
        val now = nowMinute()
        val rows =
            jdbc
                .sql(
                    "SELECT number, kind, status, title, popup, channels, updated_at, updated_by, listed, popup_start, popup_end FROM bo_notice " +
                        "WHERE $clause ORDER BY kind = 'URGENT' DESC, id DESC LIMIT ? OFFSET ?",
                ).params(params + listOf(q.size, (page - 1) * q.size))
                .query {
                    rs,
                    _,
                    ->
                    row(rs, now)
                }.list()
        return Page(rows, page, q.size, total.toInt())
    }

    fun insert(
        audience: String,
        prefix: String,
        s: NoticeSave,
        content: String,
        actor: String,
    ): String {
        val number = numbers.next(prefix, "bo_notice")
        val now = Business.now()
        jdbc
            .sql(
                "INSERT INTO bo_notice (number, audience, kind, status, title, content, popup, channels, listed, popup_start, popup_end, " +
                    "created_at, created_by, updated_at, updated_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).params(listOf(number, audience, s.kind, s.status, s.title.trim(), content, s.popup, s.channels, s.listed, s.popupStart, s.popupEnd, now, actor, now, actor))
            .update()
        return number
    }

    fun update(
        audience: String,
        number: String,
        s: NoticeSave,
        content: String,
        actor: String,
    ) {
        jdbc
            .sql(
                "UPDATE bo_notice SET kind = ?, status = ?, title = ?, content = ?, popup = ?, channels = ?, listed = ?, popup_start = ?, popup_end = ?, " +
                    "updated_at = ?, updated_by = ? WHERE audience = ? AND number = ?",
            ).params(listOf(s.kind, s.status, s.title.trim(), content, s.popup, s.channels, s.listed, s.popupStart, s.popupEnd, Business.now(), actor, audience, number))
            .update()
    }

    fun delete(
        audience: String,
        number: String,
    ) {
        jdbc.sql("DELETE FROM bo_notice WHERE audience = ? AND number = ?").params(audience, number).update()
        jdbc.sql("DELETE FROM bo_notice_popup_state WHERE number = ?").param(number).update()
    }

    /** 지금 팝업으로 나갈 공지 — 게시 · 목록 노출 · 팝업 노출 · 기간 안 · 채널이 모두 맞아야 한다 */
    fun popups(channel: String): List<NoticeDetail> {
        val now = nowMinute()
        return jdbc
            .sql(
                "SELECT $columns FROM bo_notice WHERE audience = 'BO' AND status = 'PUBLISHED' AND listed = 'SHOW' AND popup = 'SHOW' " +
                    "AND (popup_start IS NULL OR popup_start <= ?) AND (popup_end IS NULL OR popup_end > ?) " +
                    "AND (',' || channels || ',' LIKE '%,ALL,%' OR ',' || channels || ',' LIKE ?) ORDER BY kind = 'URGENT' DESC, id DESC",
            ).params(now, now, "%,$channel,%")
            .query { rs, _ -> detail(rs) }
            .list()
    }

    fun seen(
        loginId: String,
        scopeKey: String,
    ): Set<String> =
        jdbc
            .sql("SELECT number FROM bo_notice_popup_state WHERE login_id = ? AND scope_key = ?")
            .params(loginId, scopeKey)
            .query(String::class.java)
            .list()
            .filterNotNull()
            .toSet()

    fun remember(
        number: String,
        loginId: String,
        scopeKey: String,
    ) {
        jdbc.sql("DELETE FROM bo_notice_popup_state WHERE created_at < ?").param(DbTime.format(Instant.now().minus(STATE_KEEP))).update()
        jdbc
            .sql("INSERT INTO bo_notice_popup_state (number, login_id, scope_key, created_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
            .params(number, loginId, scopeKey, Business.now())
            .update()
    }

    private fun row(
        rs: java.sql.ResultSet,
        now: String,
    ): NoticeRow {
        val listed = rs.getString(9)
        val start = rs.getString(10)
        val end = rs.getString(11)
        val on = rs.getString(3) == NoticeApi.PUBLISHED && listed == SHOW && rs.getString(5) == SHOW
        return NoticeRow(
            rs.getString(1),
            rs.getString(2),
            rs.getString(3),
            rs.getString(4),
            rs.getString(5),
            rs.getString(6),
            rs.getString(7),
            rs.getString(8),
            listed,
            start,
            end,
            popupState(on, start, end, now),
        )
    }

    private fun popupState(
        on: Boolean,
        start: String?,
        end: String?,
        now: String,
    ) = when {
        !on -> "OFF"
        start != null && start > now -> "WAITING"
        end != null && end <= now -> "ENDED"
        else -> "ACTIVE"
    }

    private fun detail(rs: java.sql.ResultSet) =
        NoticeDetail(
            rs.getString(1),
            rs.getString(2),
            rs.getString(3),
            rs.getString(4),
            rs.getString(5),
            rs.getString(6),
            rs.getString(7),
            rs.getString(8),
            rs.getString(9),
            rs.getString(10),
            rs.getString(11),
            rs.getString(12),
            rs.getString(13),
            rs.getString(14),
        )

    companion object {
        const val SHOW = "SHOW"
        val KINDS = setOf("URGENT", "NORMAL")
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
        val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm").withResolverStyle(ResolverStyle.STRICT)
        private val STATE_KEEP: Duration = Duration.ofDays(2)

        fun nowMinute(): String = LocalDateTime.now(SEOUL).format(MINUTE)

        /** `2026-12-08T09:30` 꼴 그대로만 — 일시는 글자로 저장하고 글자로 견주므로 자릿수가 같아야 한다 */
        private val MINUTE_SHAPE = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}")
        private const val MIN_YEAR = 1900

        /**
         * 일시 읽기 — 꼴이 다르면 null. [MINUTE] 의 `uuuu` 는 부호를 붙인 다섯 자리 연도(`+12345-01-01T00:00`)도 받는데,
         * 그 글자는 `'+' < '2'` 라 지금보다 앞으로 견주어진다(미래 일시가 과거로 통한다)
         */
        fun parseMinute(text: String): LocalDateTime? =
            if (!MINUTE_SHAPE.matches(text)) null else runCatching { LocalDateTime.parse(text, MINUTE) }.getOrNull()?.takeIf { it.year >= MIN_YEAR }
    }
}

/** 공지 API 하나의 틀 — BO · 서비스가 같은 규칙을 쓰고, 표의 `audience` 와 첨부 폴더만 다르다 */
abstract class NoticeApi(
    protected val store: NoticeStore,
    protected val attachments: Attachments,
    private val audience: String,
    private val menu: String,
    private val prefix: String,
) {
    /** 이 메뉴를 읽을 수 있는 등급인가 — BO 공지는 모든 계정, 서비스 공지는 사용자 이상 */
    protected abstract fun canRead(role: Role?): Boolean

    /** 목록을 접속 기기로 거를 때의 채널 — null 이면 거르지 않는다 */
    protected abstract fun listChannel(ctx: RequestContext): String?

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/list")
    fun list(
        @RequestBody q: NoticeListRequest,
        req: HttpServletRequest,
    ): Page<NoticeRow> {
        val ctx = reader(req)
        Page.check(q.page, q.size)
        val writer = isWriter(ctx.role)
        val page = store.page(audience, q, writer, if (writer) null else listChannel(ctx))
        // 작성 권한이 없으면 수정자의 로그인 ID 를 주지 않는다 — 읽는 데 필요 없고 로그인 시도의 재료가 된다
        return if (writer) page else page.copy(items = page.items.map { it.copy(updatedBy = "") })
    }

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/detail")
    fun detail(
        @RequestBody k: NoticeKey,
        req: HttpServletRequest,
    ): NoticeDetail {
        val ctx = reader(req)
        val n = readable(k.number, ctx)
        return if (isWriter(ctx.role)) n else n.copy(createdBy = "", updatedBy = "")
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = "NOTICE_SAVE")
    @PostMapping("/save")
    fun save(
        @RequestBody body: NoticeSave,
        req: HttpServletRequest,
    ): NoticeDetail {
        val ctx = RequestContext.of(req)
        val s = body.normalized()
        checkFields(s)
        checkDisplay(s)
        val number = s.number?.takeIf { it.isNotBlank() }
        val existing = number?.let { store.find(audience, it) ?: Business.notFound() }
        val images =
            existing
                ?.let { e ->
                    attachments
                        .list(menu, e.number)
                        .filter { it.mime in IMAGE_TYPES }
                        .map { it.id }
                        .toSet()
                }.orEmpty()
        val clean = RichDoc.clean(s.content.ifBlank { RichDoc.EMPTY }, images)
        if (s.status == PUBLISHED && !clean.hasContent) throw ApiException.invalid("내용을 입력하세요.")
        val saved =
            if (existing == null) {
                store.insert(audience, prefix, s, clean.text, ctx.actor)
            } else {
                store.update(audience, existing.number, s, clean.text, ctx.actor)
                existing.number
            }
        // 본문은 감사 로그에 싣지 않는다 — 무엇을 어떤 상태로 바꿨는지만
        ctx.requestBody =
            linkedMapOf(
                "audience" to audience,
                "number" to saved,
                "kind" to s.kind,
                "status" to s.status,
                "listed" to s.listed,
                "popup" to s.popup,
                "popupStart" to s.popupStart,
                "popupEnd" to s.popupEnd,
                "channels" to s.channels,
            )
        return store.find(audience, saved)!!
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = "NOTICE_DELETE")
    @PostMapping("/delete")
    fun delete(
        @RequestBody k: NoticeKey,
    ): NoticeKey {
        val n = store.find(audience, k.number) ?: Business.notFound()
        attachments.deleteAll(menu, n.number)
        store.delete(audience, n.number)
        return k
    }

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/attachment/list")
    fun attachmentList(
        @RequestBody k: AttachmentKey,
        req: HttpServletRequest,
    ): List<AttachmentRow> {
        val ctx = reader(req)
        val rows = attachments.list(menu, readable(k.number, ctx).number)
        return if (isWriter(ctx.role)) rows else rows.map { it.copy(createdBy = "") }
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = "FILE_UPLOAD")
    @PostMapping("/attachment/upload")
    fun attachmentUpload(
        @RequestParam("number") number: String,
        @RequestPart("file") file: MultipartFile,
        req: HttpServletRequest,
    ): AttachmentRow = attachments.save(menu, (store.find(audience, number) ?: Business.notFound()).number, file, req)

    @BackofficeApi(minRole = [MinRole.ANY], action = "FILE_DOWNLOAD")
    @PostMapping("/attachment/download")
    fun attachmentDownload(
        @RequestBody q: AttachmentDownload,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> = attachments.download(menu, q.copy(number = readable(q.number, reader(req)).number), req)

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/attachment/image")
    fun attachmentImage(
        @RequestBody r: AttachmentRef,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> = attachments.image(menu, r.copy(number = readable(r.number, reader(req)).number), req)

    @BackofficeApi(minRole = [MinRole.OWNER], action = "FILE_DELETE")
    @PostMapping("/attachment/delete")
    fun attachmentDelete(
        @RequestBody r: AttachmentRef,
        req: HttpServletRequest,
    ): AttachmentRef {
        val n = store.find(audience, r.number) ?: Business.notFound()
        attachments.delete(menu, r.copy(number = n.number), req)
        return r
    }

    private fun reader(req: HttpServletRequest): RequestContext {
        val ctx = RequestContext.of(req)
        if (!canRead(ctx.role)) throw ApiException.denied()
        return ctx
    }

    /** 임시저장 · 목록 미노출 공지는 작성 권한자만 본다 */
    private fun readable(
        number: String,
        ctx: RequestContext,
    ): NoticeDetail {
        val n = store.find(audience, number) ?: Business.notFound()
        if ((n.status != PUBLISHED || n.listed != NoticeStore.SHOW) && !isWriter(ctx.role)) Business.notFound()
        return n
    }

    private fun checkFields(s: NoticeSave) {
        if (s.kind !in NoticeStore.KINDS) throw ApiException.invalid("종류가 올바르지 않습니다.")
        if (s.status != PUBLISHED && s.status != "DRAFT") throw ApiException.invalid("상태가 올바르지 않습니다.")
        if (s.popup != "SHOW" && s.popup != "HIDE") throw ApiException.invalid("팝업 값이 올바르지 않습니다.")
        val title = s.title.trim()
        if (!backoffice.server.web.Visible
                .has(title) || title.length > MAX_TITLE
        ) {
            throw ApiException.invalid("제목은 1 ~ ${MAX_TITLE}자로 입력하세요.")
        }
        val channels = s.channels.split(',')
        if (channels.any { it !in CHANNELS } || channels.distinct().size != channels.size) throw ApiException.invalid("채널이 올바르지 않습니다.")
    }

    private fun checkDisplay(s: NoticeSave) {
        if (s.listed != NoticeStore.SHOW && s.listed != "HIDE") throw ApiException.invalid("목록 노출 값이 올바르지 않습니다.")
        val start = s.popupStart?.let { minute(it) }
        val end = s.popupEnd?.let { minute(it) }
        if (start != null && end != null && !end.isAfter(start)) throw ApiException.invalid("팝업 종료 일시는 시작 일시보다 뒤여야 합니다.")
    }

    private fun minute(v: String): LocalDateTime = NoticeStore.parseMinute(v) ?: throw ApiException.invalid("팝업 노출 일시가 올바르지 않습니다.")

    private fun isWriter(role: Role?) = role == Role.OWNER || role == Role.PRIMARY_OWNER

    companion object {
        const val PUBLISHED = "PUBLISHED"
        const val MAX_TITLE = 100
        val CHANNELS = setOf("ALL", "ANDROID", "IOS", "WEB")
        val IMAGE_TYPES = setOf("image/jpeg", "image/png")

        /** 접속 기기 — 바꿀 수 있는 값이라 노출 구분에만 쓴다 (docs/22. 공지사항.md §2-3) */
        fun channelOf(os: String?): String {
            val name = os.orEmpty()
            return when {
                name.startsWith("Android") -> "ANDROID"
                name.startsWith("iOS") || name.startsWith("iPadOS") -> "IOS"
                else -> "WEB"
            }
        }
    }
}

@RestController
@RequestMapping("/api/service-notice")
class ServiceNoticeController(
    store: NoticeStore,
    attachments: Attachments,
) : NoticeApi(store, attachments, "SERVICE", "service-notice", "SNT") {
    override fun canRead(role: Role?) = role != null && MinRole.USER.allows(role)

    /** 서비스 공지의 채널은 고객 기기를 뜻한다 — 직원 화면의 목록을 직원 기기로 거르지 않는다 */
    override fun listChannel(ctx: RequestContext): String? = null
}

/** BO 공지 — 직원용. 로그인 팝업은 이 공지만 띄운다 */
@RestController
@RequestMapping("/api/bo-notice")
class BoNoticeController(
    store: NoticeStore,
    attachments: Attachments,
) : NoticeApi(store, attachments, "BO", "bo-notice", "BNT") {
    override fun canRead(role: Role?) = role != null

    override fun listChannel(ctx: RequestContext): String? = channelOf(ctx.os)

    @BackofficeApi(minRole = [MinRole.ANY], action = "NOTICE_POPUP_LIST")
    @PostMapping("/popup/list")
    fun popupList(req: HttpServletRequest): List<NoticePopup> {
        val ctx = RequestContext.of(req)
        val closed = store.seen(ctx.actor, sessionKey(ctx))
        val hidden = store.seen(ctx.actor, todayKey())
        return store
            .popups(channelOf(ctx.os))
            .asSequence()
            .filter { it.number !in closed && (it.kind == URGENT || it.number !in hidden) }
            .take(MAX_POPUPS)
            .map { NoticePopup(it.number, it.kind, it.title, it.content) }
            .toList()
    }

    /** 긴급공지 닫기 — 누가 · 언제 · 어떤 공지가 감사 로그에 남는다 */
    @BackofficeApi(minRole = [MinRole.ANY], action = "NOTICE_ACK")
    @PostMapping("/popup/ack")
    fun popupAck(
        @RequestBody body: NoticeKey,
        req: HttpServletRequest,
    ): NoticeKey {
        val ctx = RequestContext.of(req)
        val n = closing(body.number, ctx)
        if (n == null) {
            // 이 사람에게 떠 있지 않은 공지다(내려갔거나 대상이 아니다) — 닫기는 막지 않되, 기록이 "확인함" 으로 읽히지 않게 적는다
            ctx.requestBody = linkedMapOf("number" to body.number, "shown" to "false")
            return body
        }
        if (n.kind != URGENT) throw ApiException.invalid("긴급공지가 아닙니다.")
        store.remember(n.number, ctx.actor, sessionKey(ctx))
        return body
    }

    @BackofficeApi(minRole = [MinRole.ANY], action = "NOTICE_POPUP_CLOSE")
    @PostMapping("/popup/close")
    fun popupClose(
        @RequestBody body: NoticeClose,
        req: HttpServletRequest,
    ): NoticeKey {
        val ctx = RequestContext.of(req)
        val n = closing(body.number, ctx) ?: return NoticeKey(body.number)
        // 긴급공지는 오늘 하루 보지 않기로 넘길 수 없다 — 요청을 직접 보내도 서버가 거절한다
        if (n.kind == URGENT) throw ApiException.invalid("긴급공지는 오늘 하루 보지 않기를 쓸 수 없습니다.")
        store.remember(n.number, ctx.actor, sessionKey(ctx))
        if (body.hideToday) store.remember(n.number, ctx.actor, todayKey())
        return NoticeKey(n.number)
    }

    /** 팝업의 이미지 — 지금 이 사람에게 팝업으로 나가는 공지의 이미지만 */
    @BackofficeApi(minRole = [MinRole.ANY], action = "NOTICE_POPUP_IMAGE")
    @PostMapping("/popup/image")
    fun popupImage(
        @RequestBody body: AttachmentRef,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val n = popupTarget(body.number, RequestContext.of(req))
        return attachments.image("bo-notice", body.copy(number = n.number), req)
    }

    private fun popupTarget(
        number: String,
        ctx: RequestContext,
    ): NoticeDetail = store.popups(channelOf(ctx.os)).firstOrNull { it.number == number } ?: Business.notFound()

    /** 팝업을 띄운 사이 숨김 · 기간 종료로 내려간 공지 — 닫기가 막히지 않게 기록 없이 끝낸다 (null) */
    private fun closing(
        number: String,
        ctx: RequestContext,
    ): NoticeDetail? {
        val shown = store.popups(channelOf(ctx.os)).firstOrNull { it.number == number }
        if (shown != null) return shown
        // 게시된 적 없는 공지(임시저장)는 없는 번호와 같게 답한다 — 응답의 차이로 번호가 있는지 알아내지 못하게.
        // 게시한 뒤 숨긴 공지는 팝업을 띄운 사이 내려간 것일 수 있어 기록 없이 끝낸다
        val n = store.find("BO", number) ?: Business.notFound()
        val writer = ctx.role == Role.OWNER || ctx.role == Role.PRIMARY_OWNER
        if (!writer && n.status != PUBLISHED) Business.notFound()
        return null
    }

    private fun sessionKey(ctx: RequestContext): String {
        val s = ctx.sessionInfo ?: throw ApiException.denied()
        return "S:" + Digests.sha256(s.idHash).toHexString()
    }

    /** 오늘 하루 보지 않기 — 누른 시각부터 24시간이 아니라 한국 날짜가 바뀌면 풀린다 */
    private fun todayKey() = "D:" + LocalDate.now(NoticeStore.SEOUL)

    private companion object {
        const val URGENT = "URGENT"
        const val MAX_POPUPS = 20
    }
}
