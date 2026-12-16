package backoffice.server.breach

import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.business.BusinessNumbers
import backoffice.server.notice.NoticeStore
import backoffice.server.notice.RichDoc
import backoffice.server.web.ApiException
import backoffice.server.web.Menu
import backoffice.server.web.MenuCatalog
import backoffice.server.web.Page
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.time.LocalDateTime

/*
 * 개인정보 유출 공지 — 법정 항목을 칸마다 받아 게시하고, 대상자별 통지를 기록한다.
 * 근거(2026-12-07 law.go.kr 원문 확인):
 *  - 개인정보 보호법 제34조① 1 ~ 6호 — 통지할 사항 → 칸 items · occurred · selfHelp · response · contact · rights
 *  - 같은 조② · 시행령 제39조의2② — 유출 가능성 통지 (1 ~ 3호 사항 + 확정되면 추가 통지한다는 사실)
 *  - 시행령 제39조③ · 제39조의3④ — 연락처를 모르는 등 정당한 사유면 홈페이지에 30일 이상 게시해 통지를 갈음
 *  - 시행령 제39조의3③ — 실제로 유출되지 않았음을 확인하면 그 사실을 통지 (종류 CLEARED)
 *  - 시행령 제39조① — 안 때부터 72시간 이내 통지 → 화면에 기한 표시
 * 메뉴 · 권한 · 게시 규칙은 사용자 결정 (2026-12-07): 별도 메뉴, owner 이상, 30일 전 내림 · 게시 후 삭제 금지, 통지는 수기 기록.
 */

/** 공지 한 건의 지금 상태 — 요청마다 서버 시계로 판정한다 */
object BreachState {
    const val DRAFT = "DRAFT"
    const val WAITING = "WAITING"
    const val POSTING = "POSTING"
    const val ENDED = "ENDED"
    const val TAKEN_DOWN = "TAKEN_DOWN"

    fun of(
        status: String,
        postStart: String?,
        postEnd: String?,
        now: String = NoticeStore.nowMinute(),
    ): String =
        when {
            status == PiiBreachStore.DRAFT -> DRAFT
            status == PiiBreachStore.TAKEN_DOWN -> TAKEN_DOWN
            postStart != null && postStart > now -> WAITING
            postEnd != null && postEnd <= now -> ENDED
            else -> POSTING
        }
}

data class BreachRow(
    val number: String,
    val kind: String,
    val status: String,
    val state: String,
    val title: String,
    val knownAt: String?,
    val deadline: String?,
    val postStart: String?,
    val postEnd: String?,
    val subjects: Int,
    val notified: Int,
    val updatedAt: String,
    val updatedBy: String,
)

data class BreachDetail(
    val number: String,
    val kind: String,
    val status: String,
    val state: String,
    val title: String,
    val items: List<String>,
    val occurred: String,
    val selfHelp: String,
    val response: String,
    val contact: String,
    val rights: String,
    val extra: String,
    val knownAt: String?,
    /** 통지 기한 — 안 시각 + 72시간 (시행령 제39조①) */
    val deadline: String?,
    val postStart: String?,
    val postEnd: String?,
    /** 게시 일수 — 종료 일시 = 시작 + 일수 */
    val postDays: Int,
    /** 공지문 안의 본인 조회 버튼 — 켜져 있으면 [lookupLabel] · [lookupUrl] 이 있다 */
    val lookupOn: Boolean,
    val lookupLabel: String?,
    val lookupUrl: String?,
    /** 이 시각부터 내릴 수 있다 — 게시 시작 + 30일 (시행령 제39조③) */
    val takeDownFrom: String?,
    val publishedAt: String?,
    val publishedBy: String?,
    val takenDownAt: String?,
    val takenDownBy: String?,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val subjects: Int,
    val notified: Int,
    val failed: Int,
)

data class BreachList(
    val kind: String? = null,
    val state: String? = null,
    val q: String? = null,
    val page: Int = 1,
    val size: Int = 10,
)

data class BreachSave(
    val number: String? = null,
    val kind: String = "LEAK",
    val title: String = "",
    val items: List<String> = emptyList(),
    val occurred: String = "",
    val selfHelp: String = "",
    val response: String = "",
    val contact: String = "",
    val rights: String = "",
    val extra: String = "",
    val knownAt: String? = null,
    val postStart: String? = null,
    /** 게시 일수 — 30 이상. 종료 일시는 서버가 시작 + 일수로 정한다 */
    val postDays: String = PiiBreachStore.MIN_POST_DAYS.toString(),
    val lookupOn: Boolean = false,
    val lookupLabel: String? = null,
    val lookupUrl: String? = null,
)

/** 게시한 공지의 고치기 전 내용 한 벌 — [replacedAt] 에 [replacedBy] 가 새 내용으로 바꿨다 */
data class BreachHistoryRow(
    val id: String,
    val kind: String,
    val title: String,
    val items: List<String>,
    val occurred: String,
    val selfHelp: String,
    val response: String,
    val contact: String,
    val rights: String,
    val extra: String,
    val knownAt: String?,
    val postStart: String?,
    val postEnd: String?,
    val postDays: Int,
    val lookupOn: Boolean,
    val lookupLabel: String?,
    val lookupUrl: String?,
    val updatedAt: String,
    val updatedBy: String,
    val replacedAt: String,
    val replacedBy: String,
)

data class BreachKey(
    val number: String = "",
)

/** 왼쪽 메뉴 — 서비스 공지(1) · 서비스 차단공지(2) 다음 */
@Component
class PiiBreachMenus : MenuCatalog {
    override fun menus(): List<Menu> =
        listOf(
            Menu(
                PiiBreachStore.SCREEN,
                "개인정보 유출 공지",
                3,
                listOf("list", "detail", "create", "update", "delete").associateWith { Menu.Feature(MinRole.OWNER, false) },
            ),
        )
}

@Component
class PiiBreachStore(
    private val jdbc: JdbcClient,
    private val numbers: BusinessNumbers,
) {
    /** 저장할 값 — 문서 칸은 허용 목록으로 다시 만든 값이다 */
    data class Draft(
        val kind: String,
        val title: String,
        val items: List<String>,
        val occurred: String,
        val selfHelp: String,
        val response: String,
        val contact: String,
        val rights: String,
        val extra: String,
        val knownAt: String?,
        val postStart: String?,
        val postEnd: String?,
        val postDays: Int,
        val lookupOn: Boolean,
        val lookupLabel: String?,
        val lookupUrl: String?,
    )

    private val columns =
        "number, kind, status, title, items, occurred, self_help, response, contact, rights, extra, known_at, post_start, post_end, " +
            "published_at, published_by, taken_down_at, taken_down_by, created_at, created_by, updated_at, updated_by, post_days, " +
            "lookup_on, lookup_label, lookup_url"

    private val counts =
        "(SELECT COUNT(*) FROM bo_pii_breach_subject s WHERE s.breach_number = b.number), " +
            "(SELECT COUNT(*) FROM bo_pii_breach_subject s WHERE s.breach_number = b.number AND s.notify_result = 'DONE'), " +
            "(SELECT COUNT(*) FROM bo_pii_breach_subject s WHERE s.breach_number = b.number AND s.notify_result = 'FAILED')"

    fun find(number: String): BreachDetail? =
        jdbc
            .sql("SELECT $columns, $counts FROM bo_pii_breach b WHERE number = ?")
            .param(number)
            .query { rs, _ -> detail(rs) }
            .optional()
            .orElse(null)

    fun page(q: BreachList): Page<BreachRow> {
        val where = mutableListOf("1 = 1")
        val params = mutableListOf<Any>()
        q.kind?.takeIf { it.isNotEmpty() }?.let {
            if (it !in KINDS) throw ApiException.invalid("종류가 올바르지 않습니다.")
            where += "kind = ?"
            params += it
        }
        q.state?.takeIf { it.isNotEmpty() }?.let { stateClause(it, where, params) }
        q.q?.trim()?.takeIf { it.isNotEmpty() }?.let {
            where += "title LIKE ? ESCAPE '\\'"
            params += "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        }
        val clause = where.joinToString(" AND ")
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_pii_breach b WHERE $clause")
                .params(params)
                .query(Long::class.java)
                .single()
        val page = q.page.coerceAtLeast(1)
        val now = NoticeStore.nowMinute()
        val rows =
            jdbc
                .sql(
                    "SELECT number, kind, status, title, known_at, post_start, post_end, updated_at, updated_by, " +
                        "(SELECT COUNT(*) FROM bo_pii_breach_subject s WHERE s.breach_number = b.number), " +
                        "(SELECT COUNT(*) FROM bo_pii_breach_subject s WHERE s.breach_number = b.number AND s.notify_result = 'DONE') " +
                        "FROM bo_pii_breach b WHERE $clause ORDER BY id DESC LIMIT ? OFFSET ?",
                ).params(params + listOf(q.size, (page - 1) * q.size))
                .query { rs, _ ->
                    BreachRow(
                        number = rs.getString(1),
                        kind = rs.getString(2),
                        status = rs.getString(3),
                        state = BreachState.of(rs.getString(3), rs.getString(6), rs.getString(7), now),
                        title = rs.getString(4),
                        knownAt = rs.getString(5),
                        deadline = deadline(rs.getString(5)),
                        postStart = rs.getString(6),
                        postEnd = rs.getString(7),
                        subjects = rs.getInt(10),
                        notified = rs.getInt(11),
                        updatedAt = rs.getString(8),
                        updatedBy = rs.getString(9),
                    )
                }.list()
        return Page(rows, page, q.size, total.toInt())
    }

    /** 서비스에 지금 게시 중인 공지 — 나중에 게시한 것이 앞이다 */
    fun posting(
        page: Int,
        size: Int,
    ): Page<BreachDetail> {
        val now = NoticeStore.nowMinute()
        val clause = "status = '$PUBLISHED' AND (post_start IS NULL OR post_start <= ?) AND (post_end IS NULL OR post_end > ?)"
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_pii_breach b WHERE $clause")
                .params(now, now)
                .query(Long::class.java)
                .single()
        val p = page.coerceAtLeast(1)
        val rows =
            jdbc
                .sql("SELECT $columns, $counts FROM bo_pii_breach b WHERE $clause ORDER BY post_start DESC, id DESC LIMIT ? OFFSET ?")
                .params(now, now, size, (p - 1) * size)
                .query { rs, _ -> detail(rs) }
                .list()
        return Page(rows, p, size, total.toInt())
    }

    private fun stateClause(
        state: String,
        where: MutableList<String>,
        params: MutableList<Any>,
    ) {
        val now = NoticeStore.nowMinute()
        when (state) {
            BreachState.DRAFT -> {
                where += "status = '$DRAFT'"
            }

            BreachState.TAKEN_DOWN -> {
                where += "status = '$TAKEN_DOWN'"
            }

            BreachState.WAITING -> {
                where += "status = '$PUBLISHED' AND post_start > ?"
                params += now
            }

            BreachState.POSTING -> {
                where += "status = '$PUBLISHED' AND (post_start IS NULL OR post_start <= ?) AND (post_end IS NULL OR post_end > ?)"
                params.addAll(listOf(now, now))
            }

            BreachState.ENDED -> {
                where += "status = '$PUBLISHED' AND (post_start IS NULL OR post_start <= ?) AND post_end <= ?"
                params.addAll(listOf(now, now))
            }

            else -> {
                throw ApiException.invalid("상태가 올바르지 않습니다.")
            }
        }
    }

    fun insert(
        d: Draft,
        actor: String,
    ): String {
        val number = numbers.next(PREFIX, "bo_pii_breach")
        val now = Business.now()
        jdbc
            .sql(
                "INSERT INTO bo_pii_breach (number, kind, status, title, items, occurred, self_help, response, contact, rights, extra, known_at, " +
                    "post_start, post_end, post_days, lookup_on, lookup_label, lookup_url, created_at, created_by, updated_at, updated_by) " +
                    "VALUES (?, ?, '$DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).params(
                listOf(
                    number,
                    d.kind,
                    d.title,
                    d.items.joinToString(","),
                    d.occurred,
                    d.selfHelp,
                    d.response,
                    d.contact,
                    d.rights,
                    d.extra,
                    d.knownAt,
                    d.postStart,
                    d.postEnd,
                    d.postDays,
                    if (d.lookupOn) 1 else 0,
                    d.lookupLabel,
                    d.lookupUrl,
                    now,
                    actor,
                    now,
                    actor,
                ),
            ).update()
        return number
    }

    /** 고치기 전 내용들 — 최근에 바뀐 것부터 [MAX_HISTORY] 벌 */
    fun history(number: String): List<BreachHistoryRow> =
        jdbc
            .sql(
                "SELECT id, kind, title, items, occurred, self_help, response, contact, rights, extra, known_at, post_start, post_end, post_days, " +
                    "lookup_on, lookup_label, lookup_url, updated_at, updated_by, replaced_at, replaced_by " +
                    "FROM bo_pii_breach_history WHERE breach_number = ? ORDER BY id DESC LIMIT $MAX_HISTORY",
            ).param(number)
            .query { rs, _ ->
                var i = 0
                BreachHistoryRow(
                    id = rs.getLong(++i).toString(),
                    kind = rs.getString(++i),
                    title = rs.getString(++i),
                    items = splitItems(rs.getString(++i)),
                    occurred = rs.getString(++i),
                    selfHelp = rs.getString(++i),
                    response = rs.getString(++i),
                    contact = rs.getString(++i),
                    rights = rs.getString(++i),
                    extra = rs.getString(++i),
                    knownAt = rs.getString(++i),
                    postStart = rs.getString(++i),
                    postEnd = rs.getString(++i),
                    postDays = rs.getInt(++i),
                    lookupOn = rs.getInt(++i) == 1,
                    lookupLabel = rs.getString(++i),
                    lookupUrl = rs.getString(++i),
                    updatedAt = rs.getString(++i),
                    updatedBy = rs.getString(++i),
                    replacedAt = rs.getString(++i),
                    replacedBy = rs.getString(++i),
                )
            }.list()

    /** 게시한 공지를 고치기 전에 지금 내용을 이력 표로 옮긴다 — 바뀌기 전 통지문을 되짚을 수 있게 */
    fun keepHistory(
        number: String,
        actor: String,
    ) {
        val cols =
            "kind, title, items, occurred, self_help, response, contact, rights, extra, known_at, post_start, post_end, post_days, " +
                "lookup_on, lookup_label, lookup_url, updated_at, updated_by"
        jdbc
            .sql("INSERT INTO bo_pii_breach_history (breach_number, $cols, replaced_at, replaced_by) SELECT number, $cols, ?, ? FROM bo_pii_breach WHERE number = ?")
            .params(Business.now(), actor, number)
            .update()
    }

    fun update(
        number: String,
        d: Draft,
        actor: String,
    ) {
        jdbc
            .sql(
                "UPDATE bo_pii_breach SET kind = ?, title = ?, items = ?, occurred = ?, self_help = ?, response = ?, contact = ?, rights = ?, extra = ?, " +
                    "known_at = ?, post_start = ?, post_end = ?, post_days = ?, lookup_on = ?, lookup_label = ?, lookup_url = ?, updated_at = ?, updated_by = ? " +
                    "WHERE number = ? AND status <> '$TAKEN_DOWN'",
            ).params(
                listOf(
                    d.kind,
                    d.title,
                    d.items.joinToString(","),
                    d.occurred,
                    d.selfHelp,
                    d.response,
                    d.contact,
                    d.rights,
                    d.extra,
                    d.knownAt,
                    d.postStart,
                    d.postEnd,
                    d.postDays,
                    if (d.lookupOn) 1 else 0,
                    d.lookupLabel,
                    d.lookupUrl,
                    Business.now(),
                    actor,
                    number,
                ),
            ).update()
    }

    fun publish(
        number: String,
        postStart: String,
        postEnd: String?,
        actor: String,
    ) {
        val now = Business.now()
        jdbc
            .sql(
                "UPDATE bo_pii_breach SET status = '$PUBLISHED', post_start = ?, post_end = ?, published_at = ?, published_by = ?, updated_at = ?, updated_by = ? " +
                    "WHERE number = ? AND status = '$DRAFT'",
            ).params(listOf(postStart, postEnd, now, actor, now, actor, number))
            .update()
    }

    fun takeDown(
        number: String,
        actor: String,
    ) {
        val now = Business.now()
        jdbc
            .sql(
                "UPDATE bo_pii_breach SET status = '$TAKEN_DOWN', taken_down_at = ?, taken_down_by = ?, updated_at = ?, updated_by = ? WHERE number = ? AND status = '$PUBLISHED'",
            ).params(now, actor, now, actor, number)
            .update()
    }

    /** 임시저장만 지운다 — 대상자도 함께 */
    fun delete(number: String) {
        jdbc.sql("DELETE FROM bo_pii_breach_subject WHERE breach_number = ?").param(number).update()
        jdbc.sql("DELETE FROM bo_pii_breach WHERE number = ? AND status = '$DRAFT'").param(number).update()
    }

    private fun detail(rs: java.sql.ResultSet): BreachDetail {
        val status = rs.getString(3)
        val start = rs.getString(13)
        val end = rs.getString(14)
        return BreachDetail(
            number = rs.getString(1),
            kind = rs.getString(2),
            status = status,
            state = BreachState.of(status, start, end),
            title = rs.getString(4),
            items = splitItems(rs.getString(5)),
            occurred = rs.getString(6),
            selfHelp = rs.getString(7),
            response = rs.getString(8),
            contact = rs.getString(9),
            rights = rs.getString(10),
            extra = rs.getString(11),
            knownAt = rs.getString(12),
            deadline = deadline(rs.getString(12)),
            postStart = start,
            postEnd = end,
            postDays = rs.getInt(23),
            lookupOn = rs.getInt(24) == 1,
            lookupLabel = rs.getString(25),
            lookupUrl = rs.getString(26),
            takeDownFrom = start?.let { plusDays(it, MIN_POST_DAYS) },
            publishedAt = rs.getString(15),
            publishedBy = rs.getString(16),
            takenDownAt = rs.getString(17),
            takenDownBy = rs.getString(18),
            createdAt = rs.getString(19),
            createdBy = rs.getString(20),
            updatedAt = rs.getString(21),
            updatedBy = rs.getString(22),
            subjects = rs.getInt(27),
            notified = rs.getInt(28),
            failed = rs.getInt(29),
        )
    }

    companion object {
        /** 메뉴 id 이자 원문 보기 화면 이름 (docs/07. 개인정보 처리.md §4-11) */
        const val SCREEN = "pii-breach"
        const val PREFIX = "PBR"
        const val DRAFT = "DRAFT"
        const val PUBLISHED = "PUBLISHED"
        const val TAKEN_DOWN = "TAKEN_DOWN"
        val KINDS = setOf("LEAK", "POSSIBLE", "CLEARED")

        /** 홈페이지 게시로 통지를 갈음할 때의 최소 게시 기간 — 시행령 제39조③ · 제39조의3④ "30일 이상" */
        const val MIN_POST_DAYS = 30L

        /** 게시 일수 상한 — 10년. 그보다 길게 둘 일은 없다고 보고 오타(300000 등)를 막는다 */
        const val MAX_POST_DAYS = 3650L

        /** 본인 조회 버튼 문구 — 비우면 이 문구 */
        const val DEFAULT_LOOKUP_LABEL = "내 개인정보 유출 여부 조회하기"

        /** 통지 기한 — 시행령 제39조① "72시간 이내" */
        const val NOTIFY_HOURS = 72L

        fun splitItems(v: String): List<String> = v.split(',').map(String::trim).filter(String::isNotEmpty)

        fun deadline(knownAt: String?): String? = knownAt?.let { LocalDateTime.parse(it, NoticeStore.MINUTE).plusHours(NOTIFY_HOURS).format(NoticeStore.MINUTE) }

        fun plusDays(
            minute: String,
            days: Long,
        ): String = LocalDateTime.parse(minute, NoticeStore.MINUTE).plusDays(days).format(NoticeStore.MINUTE)

        /** 에디터 문서를 허용 목록으로 다시 만든다 — 이미지는 받지 않는다 (docs/22. 공지사항.md §4-1) */
        const val MAX_HISTORY = 200

        fun cleanDoc(raw: String): RichDoc.Clean = RichDoc.clean(raw.ifBlank { RichDoc.EMPTY }, emptySet())
    }
}
