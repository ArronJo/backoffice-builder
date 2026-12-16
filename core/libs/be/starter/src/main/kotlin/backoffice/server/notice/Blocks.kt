package backoffice.server.notice

import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 접속 차단 상태 (docs/22. 공지사항.md §5) — 서비스 차단은 `/api/service/` 만, BO 차단은 owner 미만 계정만 막는다.
 * 요청마다 DB 를 읽지 않도록 메모리에 사본을 두고, 바꾼 직후와 10초마다 다시 읽는다. DB 를 읽지 못하면 마지막 사본을 쓴다.
 */
@Component
class Blocks(
    private val jdbc: JdbcClient,
    private val serviceBlocks: ServiceBlockStore,
) {
    data class State(
        val scope: String,
        val active: Boolean,
        val title: String,
        val message: String,
        /** 에디터 문서(JSON). [message] 는 이 문서의 글자만 뽑은 값이다 */
        val content: String,
        val updatedAt: String?,
        val updatedBy: String?,
    )

    private val log = LoggerFactory.getLogger(Blocks::class.java)

    @Volatile
    private var states: Map<String, State> = emptyMap()

    /** 아직 끝나지 않은 서비스 차단 — 나중에 등록한 것이 앞이다 */
    @Volatile
    private var openService: List<ServiceBlock> = emptyList()

    init {
        refresh()
    }

    @Scheduled(fixedDelay = REFRESH_MILLIS, initialDelay = REFRESH_MILLIS)
    fun refresh() {
        runCatching {
            states =
                jdbc
                    .sql("SELECT scope, active, title, message, content, updated_at, updated_by FROM bo_block")
                    .query { rs, _ -> State(rs.getString(1), rs.getInt(2) == 1, rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)) }
                    .list()
                    .associateBy { it.scope }
            openService = serviceBlocks.open()
        }.onFailure { log.error("차단 상태를 읽지 못했다 — 마지막 사본을 쓴다", it) }
    }

    fun get(scope: String) = states[scope] ?: State(scope, false, "", "", "", null, null)

    /** 진행 중인 서비스 차단 중 가장 나중에 등록한 것 — 시작 · 종료는 요청마다 시계로 판정한다 */
    fun service(): State? =
        openService.firstOrNull { it.phase == ServiceBlock.ACTIVE }?.let {
            State(SERVICE, true, it.title, it.message, it.content, it.updatedAt, it.updatedBy)
        }

    fun bo() = get(BO).takeIf { it.active }

    fun boBlockedError(s: State) = ApiException(503, "BO_BLOCKED", s.message, "DENIED", mapOf("title" to s.title, "content" to s.content))

    fun save(
        s: State,
        actor: String,
    ) {
        jdbc
            .sql(
                "INSERT INTO bo_block (scope, active, title, message, content, updated_at, updated_by) VALUES (?, ?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT(scope) DO UPDATE SET active = excluded.active, title = excluded.title, message = excluded.message, content = excluded.content, " +
                    "updated_at = excluded.updated_at, updated_by = excluded.updated_by",
            ).params(s.scope, if (s.active) 1 else 0, s.title, s.message, s.content, Business.now(), actor)
            .update()
        refreshAfterCommit()
    }

    /** 바꾼 값이 커밋된 뒤 사본을 다시 읽는다 */
    fun refreshAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            refresh()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = refresh()
            },
        )
    }

    companion object {
        const val BO = "BO"
        const val SERVICE = "SERVICE"
        const val REFRESH_MILLIS = 10_000L
        const val SERVICE_PREFIX = "/api/service/"

        /** 서비스 API 인가 — 서비스 차단은 이 경로만, BO 차단은 이 경로를 뺀 나머지만 막는다 */
        fun isServiceApi(path: String) = path == SERVICE_PREFIX.removeSuffix("/") || path.startsWith(SERVICE_PREFIX)
    }
}

data class BlockSave(
    val scope: String = "",
    val active: Boolean = false,
    val title: String = "",
    val content: String = "",
)

/** BO 차단 켜기 · 끄기 · 문구 — primary-owner 만. 서비스 차단은 건별로 [ServiceBlockController] 가 다룬다. 바꿀 때마다 감사 로그 `BLOCK_CHANGE` */
@RestController
class BlockController(
    private val blocks: Blocks,
) {
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/api/block/list")
    fun list(): List<Blocks.State> = listOf(blocks.get(Blocks.BO))

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = "BLOCK_CHANGE")
    @PostMapping("/api/block/save")
    fun save(
        @RequestBody body: BlockSave,
        req: HttpServletRequest,
    ): Blocks.State {
        if (body.scope != Blocks.BO) throw ApiException.invalid("차단 대상이 올바르지 않습니다.")
        val title = body.title.trim()
        // 안내문도 공지와 같은 허용 목록을 지난다. 이미지는 로그인 전 화면에 나가므로 받지 않는다
        val clean = RichDoc.clean(body.content.ifBlank { RichDoc.EMPTY }, emptySet())
        val message = RichDoc.plain(clean.text)
        if (title.length > MAX_TITLE || message.length > MAX_MESSAGE) throw ApiException.invalid("제목은 ${MAX_TITLE}자, 안내문구는 ${MAX_MESSAGE}자까지입니다.")
        if (body.active && (
                !backoffice.server.web.Visible
                    .has(title) ||
                    !backoffice.server.web.Visible
                        .has(message)
            )
        ) {
            throw ApiException.invalid("차단하려면 제목과 안내문구를 입력하세요.")
        }
        val state = Blocks.State(body.scope, body.active, title, message, clean.text, null, null)
        blocks.save(state, RequestContext.of(req).actor)
        // 안내문 전체는 감사 로그에 싣지 않는다 — 무엇을 켜고 껐는지만
        RequestContext.of(req).requestBody = linkedMapOf("scope" to body.scope, "active" to body.active.toString(), "title" to title)
        return state
    }

    private companion object {
        const val MAX_TITLE = 100
        const val MAX_MESSAGE = 1000
    }
}
