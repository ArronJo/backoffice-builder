package backoffice.server.notice

import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDateTime

/** 서비스 차단 한 건 (docs/22. 공지사항.md §5-13). 목록에서는 [message] · [content] 가 비어 있다 */
data class ServiceBlock(
    val number: String,
    val title: String,
    val message: String,
    val content: String,
    val startAt: String?,
    val endAt: String?,
    val stoppedAt: String?,
    val stoppedBy: String?,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
) {
    /** 지금 상태 — WAITING(기간 전) · ACTIVE · ENDED(기간 끝) · STOPPED(직접 종료). 요청마다 시계로 판정한다 */
    val phase: String
        get() {
            val now = NoticeStore.nowMinute()
            return when {
                stoppedAt != null -> STOPPED
                startAt != null && startAt > now -> WAITING
                endAt != null && endAt <= now -> ENDED
                else -> ACTIVE
            }
        }

    companion object {
        const val WAITING = "WAITING"
        const val ACTIVE = "ACTIVE"
        const val ENDED = "ENDED"
        const val STOPPED = "STOPPED"
    }
}

data class ServiceBlockList(
    val phase: String? = null,
    val q: String? = null,
    val page: Int = 1,
    val size: Int = 10,
)

data class ServiceBlockSave(
    val number: String? = null,
    val title: String = "",
    val content: String = "",
    val startAt: String? = null,
    val endAt: String? = null,
)

@Component
class ServiceBlockStore(
    private val jdbc: JdbcClient,
    private val numbers: backoffice.server.business.BusinessNumbers,
) {
    data class Draft(
        val title: String,
        val message: String,
        val content: String,
        val startAt: String?,
        val endAt: String?,
    )

    private val tail = "start_at, end_at, stopped_at, stopped_by, created_at, created_by, updated_at, updated_by"

    fun find(number: String): ServiceBlock? =
        jdbc
            .sql("SELECT number, title, message, content, $tail FROM bo_service_block WHERE number = ?")
            .param(number)
            .query { rs, _ -> row(rs) }
            .optional()
            .orElse(null)

    /** 아직 끝나지 않은 차단 — 나중에 등록한 것이 앞이다 */
    fun open(): List<ServiceBlock> =
        jdbc
            .sql(
                "SELECT number, title, message, content, $tail FROM bo_service_block " +
                    "WHERE stopped_at IS NULL AND (end_at IS NULL OR end_at > ?) ORDER BY id DESC",
            ).param(NoticeStore.nowMinute())
            .query { rs, _ -> row(rs) }
            .list()

    fun page(q: ServiceBlockList): Page<ServiceBlock> {
        val where = mutableListOf("1 = 1")
        val params = mutableListOf<Any>()
        q.phase?.takeIf { it.isNotEmpty() }?.let { phaseClause(it, where, params) }
        q.q?.trim()?.takeIf { it.isNotEmpty() }?.let {
            where += "title LIKE ? ESCAPE '\\'"
            params += "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        }
        val clause = where.joinToString(" AND ")
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_service_block WHERE $clause")
                .params(params)
                .query(Long::class.java)
                .single()
        val page = q.page.coerceAtLeast(1)
        val rows =
            jdbc
                .sql(
                    "SELECT number, title, '' AS message, '' AS content, $tail FROM bo_service_block " +
                        "WHERE $clause ORDER BY id DESC LIMIT ? OFFSET ?",
                ).params(params + listOf(q.size, (page - 1) * q.size))
                .query { rs, _ -> row(rs) }
                .list()
        return Page(rows, page, q.size, total.toInt())
    }

    private fun phaseClause(
        phase: String,
        where: MutableList<String>,
        params: MutableList<Any>,
    ) {
        val now = NoticeStore.nowMinute()
        when (phase) {
            ServiceBlock.WAITING -> {
                where += "stopped_at IS NULL AND start_at > ?"
                params += now
            }

            ServiceBlock.ACTIVE -> {
                where += "stopped_at IS NULL AND (start_at IS NULL OR start_at <= ?) AND (end_at IS NULL OR end_at > ?)"
                params.addAll(listOf(now, now))
            }

            ServiceBlock.ENDED -> {
                where += "stopped_at IS NULL AND (start_at IS NULL OR start_at <= ?) AND end_at <= ?"
                params.addAll(listOf(now, now))
            }

            ServiceBlock.STOPPED -> {
                where += "stopped_at IS NOT NULL"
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
        val number = numbers.next("SBK", "bo_service_block")
        val now = Business.now()
        jdbc
            .sql(
                "INSERT INTO bo_service_block (number, title, message, content, start_at, end_at, " +
                    "created_at, created_by, updated_at, updated_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).params(listOf(number, d.title, d.message, d.content, d.startAt, d.endAt, now, actor, now, actor))
            .update()
        return number
    }

    fun update(
        number: String,
        d: Draft,
        actor: String,
    ) {
        jdbc
            .sql(
                "UPDATE bo_service_block SET title = ?, message = ?, content = ?, start_at = ?, end_at = ?, updated_at = ?, updated_by = ? WHERE number = ? AND stopped_at IS NULL",
            ).params(listOf(d.title, d.message, d.content, d.startAt, d.endAt, Business.now(), actor, number))
            .update()
    }

    fun stop(
        number: String,
        actor: String,
    ) {
        val now = Business.now()
        jdbc
            .sql("UPDATE bo_service_block SET stopped_at = ?, stopped_by = ?, updated_at = ?, updated_by = ? WHERE number = ? AND stopped_at IS NULL")
            .params(now, actor, now, actor, number)
            .update()
    }

    fun delete(number: String) {
        jdbc.sql("DELETE FROM bo_service_block WHERE number = ?").param(number).update()
    }

    private fun row(rs: java.sql.ResultSet) =
        ServiceBlock(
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
        )
}

/** 서비스 차단 관리 — primary-owner 만. 바꿀 때마다 감사 로그 `BLOCK_CHANGE` */
@RestController
@RequestMapping("/api/service-block")
class ServiceBlockController(
    private val store: ServiceBlockStore,
    private val blocks: Blocks,
) {
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/list")
    fun list(
        @RequestBody q: ServiceBlockList,
    ): Page<ServiceBlock> {
        Page.check(q.page, q.size)
        return store.page(q)
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/detail")
    fun detail(
        @RequestBody k: NoticeKey,
    ): ServiceBlock = store.find(k.number) ?: Business.notFound()

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = "BLOCK_CHANGE")
    @PostMapping("/save")
    fun save(
        @RequestBody body: ServiceBlockSave,
        req: HttpServletRequest,
    ): ServiceBlock {
        val ctx = RequestContext.of(req)
        val existing = body.number?.takeIf { it.isNotBlank() }?.let { store.find(it) ?: Business.notFound() }
        if (existing != null && existing.phase !in OPEN) throw ApiException.invalid("끝난 차단은 고칠 수 없습니다. 새로 등록하세요.")
        val draft = draft(body, existing)
        val number =
            if (existing == null) {
                store.insert(draft, ctx.actor)
            } else {
                store.update(existing.number, draft, ctx.actor)
                existing.number
            }
        blocks.refreshAfterCommit()
        ctx.requestBody =
            linkedMapOf(
                "scope" to Blocks.SERVICE,
                "op" to "SAVE",
                "number" to number,
                "title" to draft.title,
                "startAt" to draft.startAt,
                "endAt" to draft.endAt,
            )
        return store.find(number)!!
    }

    /** 직접 종료 — 진행 중이면 끊고, 예약이면 취소한다. 기록은 남는다 */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = "BLOCK_CHANGE")
    @PostMapping("/stop")
    fun stop(
        @RequestBody k: NoticeKey,
        req: HttpServletRequest,
    ): ServiceBlock {
        val ctx = RequestContext.of(req)
        val b = store.find(k.number) ?: Business.notFound()
        if (b.phase !in OPEN) throw ApiException.invalid("이미 끝난 차단입니다.")
        store.stop(b.number, ctx.actor)
        blocks.refreshAfterCommit()
        ctx.requestBody = linkedMapOf("scope" to Blocks.SERVICE, "op" to "STOP", "number" to b.number, "title" to b.title)
        return store.find(b.number)!!
    }

    /** 삭제 — 진행 중인 차단은 지우면 서비스가 바로 열리므로 먼저 종료해야 한다. 지운 사실은 감사 로그에 남는다 */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = "BLOCK_CHANGE")
    @PostMapping("/delete")
    fun delete(
        @RequestBody k: NoticeKey,
        req: HttpServletRequest,
    ): NoticeKey {
        val ctx = RequestContext.of(req)
        val b = store.find(k.number) ?: Business.notFound()
        if (b.phase == ServiceBlock.ACTIVE) throw ApiException.invalid("진행 중인 차단은 먼저 종료하세요.")
        store.delete(b.number)
        blocks.refreshAfterCommit()
        ctx.requestBody = linkedMapOf("scope" to Blocks.SERVICE, "op" to "DELETE", "number" to b.number, "title" to b.title, "startAt" to b.startAt, "endAt" to b.endAt)
        return k
    }

    private fun draft(
        body: ServiceBlockSave,
        existing: ServiceBlock?,
    ): ServiceBlockStore.Draft {
        val title = body.title.trim()
        // 안내문도 공지와 같은 허용 목록을 지난다. 이미지는 받지 않는다
        val clean = RichDoc.clean(body.content.ifBlank { RichDoc.EMPTY }, emptySet())
        val message = RichDoc.plain(clean.text)
        if (!backoffice.server.web.Visible
                .has(title) ||
            !backoffice.server.web.Visible
                .has(message)
        ) {
            throw ApiException.invalid("제목과 안내문구를 입력하세요.")
        }
        if (title.length > MAX_TITLE || message.length > MAX_MESSAGE) throw ApiException.invalid("제목은 ${MAX_TITLE}자, 안내문구는 ${MAX_MESSAGE}자까지입니다.")
        val now = NoticeStore.nowMinute()
        // 시작을 비우면 지금 — 이력에 언제 시작했는지 남는다
        val given = minute(body.startAt)
        // 지난 시각을 넣으면 저장 즉시 시작하면서 기록에는 실제보다 이른 시작이 남는다 — 이미 저장된 시작 일시를 그대로 보낸 것만 받는다 (2026-12-16)
        if (given != null && given < now && given != existing?.startAt) {
            throw ApiException.invalid("차단 시작 일시가 이미 지났습니다. 바로 차단하려면 시작 일시를 비워 두세요.")
        }
        val start = given ?: existing?.startAt ?: now
        // 시작한 차단의 시작을 미래로 옮기면 "예약" 이 되어 종료 없이 지워진다 — 이력에서 차단이 사라진다
        if (existing?.phase == ServiceBlock.ACTIVE && start != existing.startAt) throw ApiException.invalid("시작한 차단의 시작 일시는 바꿀 수 없습니다. 먼저 종료하세요.")
        val end = minute(body.endAt)
        if (end != null && end <= start) throw ApiException.invalid("차단 종료 일시는 시작 일시보다 뒤여야 합니다.")
        if (end != null && end <= now) throw ApiException.invalid("차단 종료 일시가 이미 지났습니다.")
        return ServiceBlockStore.Draft(title, message, clean.text, start, end)
    }

    private fun minute(v: String?): String? {
        val text = v?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        NoticeStore.parseMinute(text) ?: throw ApiException.invalid("차단 일시가 올바르지 않습니다.")
        return text
    }

    private companion object {
        val OPEN = setOf(ServiceBlock.WAITING, ServiceBlock.ACTIVE)
        const val MAX_TITLE = 100
        const val MAX_MESSAGE = 1000
    }
}
