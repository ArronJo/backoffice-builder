package backoffice.server.audit

import backoffice.server.auth.MinRole
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.BeforeTx
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.time.ZoneId

/**
 * 감사 로그 조회 — 감사인과 owner 이상 (docs/09. 감사 로그/01. 요구사항.md §5-1). 조회한 것도 감사 로그에 남는다 (§5-2).
 * 검색 조건은 기간(필수, 한국 날짜) · 누가 · 무엇을 · 결과 (§5-8). 마지막 검증 시각 · 결과를 함께 보여 준다 (§5-9).
 */
@RestController
class AuditController(
    private val jdbc: JdbcClient,
    private val checks: ChainChecks,
) : BeforeTx {
    private val json =
        tools.jackson.databind.json.JsonMapper
            .builder()
            .build()

    data class ListRequest(
        val from: String = "",
        val to: String = "",
        val actor: String? = null,
        val action: String? = null,
        val result: String? = null,
        val page: Int = 1,
        val size: Int = 10,
    )

    data class Row(
        val seq: String,
        val occurredAt: String,
        val actor: String,
        val action: String,
        val result: String,
        val record: String,
        /** 접속 IP · 브라우저 · OS — 레코드의 client 에서 (docs/09. 감사 로그/02. 레코드.md §1-13). 2026-11-18 전 기록 · 배치는 null */
        val ip: String?,
        val browser: String?,
        val os: String?,
        /** 대상 — 처리한 계정(account.loginId), 없으면 요청에 담긴 ID(request.loginId), 첨부 기록(`FILE_…`)은 파일 이름(request.name). 로그인은 입력한 ID (docs/16. 화면.md §1-17) */
        val target: String?,
    )

    data class ListResult(
        val page: Page<Row>,
        val lastVerify: ChainChecks.VerifyResult?,
    )

    @BackofficeApi(minRole = [MinRole.AUDITOR, MinRole.OWNER])
    @PostMapping("/api/audit/list")
    fun list(
        @RequestBody body: ListRequest,
    ): ListResult {
        Page.check(body.page, body.size)
        val kst = ZoneId.of("Asia/Seoul")
        val from = runCatching { LocalDate.parse(body.from) }.getOrNull() ?: throw ApiException.invalid("기간(시작)을 입력하세요.")
        val to = runCatching { LocalDate.parse(body.to) }.getOrNull() ?: throw ApiException.invalid("기간(끝)을 입력하세요.")
        // 연도가 터무니없으면(+999999999) 시각으로 바꾸다 넘친다
        if (to.isBefore(from) || from.year !in YEARS || to.year !in YEARS) throw ApiException.invalid("기간이 올바르지 않습니다.")
        val where = StringBuilder("occurred_at >= ? AND occurred_at < ?")
        val params =
            mutableListOf<Any>(
                from.atStartOfDay(kst).toInstant().let(backoffice.server.db.DbTime::format),
                to
                    .plusDays(1)
                    .atStartOfDay(kst)
                    .toInstant()
                    .let(backoffice.server.db.DbTime::format),
            )
        body.actor?.trim()?.takeIf(String::isNotEmpty)?.let {
            where.append(" AND actor = ?")
            params += it.lowercase()
        }
        body.action?.trim()?.takeIf(String::isNotEmpty)?.let {
            where.append(" AND action = ?")
            params += it
        }
        body.result?.trim()?.takeIf(String::isNotEmpty)?.let {
            where.append(" AND result = ?")
            params += it
        }
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_audit_chain WHERE $where")
                .params(params)
                .query(Long::class.java)
                .single()
        val page = body.page.coerceAtLeast(1)
        val rows =
            jdbc
                .sql("SELECT seq, occurred_at, actor, action, result, record FROM bo_audit_chain WHERE $where ORDER BY seq DESC LIMIT ? OFFSET ?")
                .params(params + listOf(body.size, (page - 1) * body.size))
                .query { rs, _ ->
                    val record = rs.getString(6)
                    val tree = runCatching { json.readTree(record) }.getOrNull()

                    fun text(vararg path: String) = path.fold(tree) { n, k -> n?.get(k) }?.takeIf { it.isString }?.asString()
                    val action = rs.getString(4)
                    val target =
                        text("account", "loginId") ?: text("request", "loginId") ?: if (action.startsWith("FILE_")) text("request", "name") else null
                    Row(
                        rs.getLong(1).toString(),
                        rs.getString(2),
                        rs.getString(3),
                        action,
                        rs.getString(5),
                        record,
                        text("client", "ip"),
                        text("client", "browser"),
                        text("client", "os"),
                        target,
                    )
                }.list()
        return ListResult(Page(rows, page, body.size, total.toInt()), checks.lastVerify())
    }

    /** 지금 체인 검증 — 어긋난 줄을 찾아도 요청 자체는 성공이고, 결과는 ok · firstBad 로 준다 (§5-9) */
    @BackofficeApi(minRole = [MinRole.AUDITOR, MinRole.OWNER])
    @PostMapping(VERIFY_PATH)
    fun verify(req: HttpServletRequest): ChainChecks.VerifyResult =
        RequestContext.of(req).chainVerified
            ?: throw ApiException(409, "VERIFY_RUNNING", "체인 검증이 이미 진행 중입니다. 잠시 뒤 다시 시도하세요.", "REJECTED_DUPLICATE")

    /** 전체 체인을 읽는 일이라 트랜잭션 전에 한다 — 안에서 하면 읽는 동안 다른 모든 쓰기가 밀린다. 이미 도는 중이면 [verify] 가 409 로 답한다 */
    override fun before(
        ctx: RequestContext,
        admitted: Boolean,
    ) {
        if (admitted && ctx.path == VERIFY_PATH) ctx.chainVerified = checks.verifyIfIdle()
    }

    private companion object {
        const val VERIFY_PATH = "/api/audit/verify"
        val YEARS = 2000..9999
    }
}
