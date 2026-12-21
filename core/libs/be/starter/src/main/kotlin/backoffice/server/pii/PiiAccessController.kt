package backoffice.server.pii

import backoffice.crypto.Digests
import backoffice.crypto.Randoms
import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.account.Account
import backoffice.server.account.Accounts
import backoffice.server.auth.Envelopes
import backoffice.server.auth.MinRole
import backoffice.server.auth.PasswordConfirm
import backoffice.server.auth.PasswordRule
import backoffice.server.auth.Role
import backoffice.server.db.DbTime
import backoffice.server.web.ApiCatalog
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.MenuCatalog
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.ObjectProvider
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 개인정보 권한 관리 — 요청 · 결재 · 목록 · 이력 (docs/07. 개인정보 처리.md §4-11 ~ §4-21) · 원문 보기 비밀번호 확인 (§4-2 ~ §4-9).
 * 같은 기준을 `approval: true` 기능(`FEATURE`)에도 쓴다 (§4-21 · docs/14. 빌더 구조.md §6-6).
 */
@RestController
class PiiAccessController(
    private val jdbc: JdbcClient,
    private val accounts: Accounts,
    private val access: AccessRequests,
    private val envelopes: Envelopes,
    private val catalog: ApiCatalog,
    private val menus: ObjectProvider<MenuCatalog>,
    private val passwordConfirm: PasswordConfirm,
) {
    data class RequestBody(
        val kind: String = "PII_VIEW",
        val target: String = "",
        val approver: String = "",
        /** 본인 비밀번호 봉투 — 요청할 때도 다시 확인한다 (docs/07. 개인정보 처리.md §4-12-1) */
        val sealed: Sealed? = null,
    )

    data class Decide(
        val id: String = "",
        /** 결재자 비밀번호 봉투 — 승인 · 반려할 때도 다시 확인한다 (docs/07. 개인정보 처리.md §4-12-1) */
        val sealed: Sealed? = null,
    )

    data class Row(
        val id: String,
        val kind: String,
        val target: String,
        val requester: String,
        val requesterEmployeeNo: String,
        val approver: String,
        val status: String,
        val requestedAt: String,
        val decidedAt: String?,
        val expiresAt: String?,
    )

    data class ListRequest(
        val status: String? = null,
        val page: Int = 1,
        val size: Int = 10,
    )

    data class Approver(
        val loginId: String,
        @Pii(PiiType.NAME_KO) val name: String,
        val role: String,
        val deptCode: String,
    )

    /** 결재할 수 있는 사람 — 결재자 · owner · primary-owner (docs/05. 계정 그룹.md §3-14) */
    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/pii-access/approvers")
    fun approvers(): List<Approver> =
        accounts
            .all()
            .filter(::canApprove)
            .map { Approver(it.loginId, it.name, it.role.name, it.deptCode) }

    /** 결재할 수 있는 계정 — 목록과 요청 검증이 같은 판정을 쓴다. 요청 값은 믿지 않고 DB 값으로 본다 (docs/02. API 규칙.md §1-6) */
    private fun canApprove(a: Account) = a.role in setOf(Role.APPROVER, Role.OWNER, Role.PRIMARY_OWNER) && a.roleValid && a.lockedReason == null

    data class Target(
        val kind: String,
        val target: String,
        val name: String,
    )

    /** 권한을 요청할 수 있는 대상 — 개인정보 화면(`@PiiScreen`)과 결재 기능(`approval`) */
    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/pii-access/targets")
    fun targets(): List<Target> {
        val names =
            menus
                .orderedStream()
                .flatMap { it.menus().stream() }
                .toList()
                .associate { it.id to it.name }
        val screens =
            catalog
                .all()
                .mapNotNull { it.screen }
                .distinct()
                .map { Target("PII_VIEW", it, names[it] ?: it) }
        val features =
            catalog.all().map { it.api.approval }.filter(String::isNotEmpty).distinct().map {
                Target("FEATURE", it, (names[it.substringBefore('.')] ?: it.substringBefore('.')) + " · " + it.substringAfter('.'))
            }
        return screens + features
    }

    /** 요청 — 이미 있으면 "이미 권한이 있습니다", 결재 중이면 "결재 중인 요청이 있습니다" (§4-16). owner 이상은 결재 없이 쓴다 */
    @BackofficeApi(minRole = [MinRole.USER], action = "PII_ACCESS_REQUEST")
    @PostMapping("/api/pii-access/request")
    fun request(
        @org.springframework.web.bind.annotation.RequestBody body: RequestBody,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val s = ctx.sessionInfo!!
        if (ctx.role != Role.USER) throw ApiException.invalid("owner 이상은 결재 없이 씁니다.")
        val kind = runCatching { AccessRequests.Kind.valueOf(body.kind) }.getOrElse { throw ApiException.invalid("요청 종류가 올바르지 않습니다.") }
        if (targets().none { it.kind == kind.name && it.target == body.target }) throw ApiException.invalid("요청할 수 없는 대상입니다.")
        if (access.hasValid(kind, body.target, s)) return mapOf("message" to "이미 권한이 있습니다.")
        if (access.hasPending(kind, body.target, s.loginId)) return mapOf("message" to "결재 중인 요청이 있습니다.")
        val approver = accounts.find(PasswordRule.normalizeId(body.approver))
        // 같은 사람의 다른 ID(로컬 결재자 계정과 AD 로그인 등)로 자기 요청을 결재하지 못하게 사번까지 본다
        if (approver == null || !canApprove(approver) || approver.loginId == s.loginId || samePerson(approver.employeeNo, s.employeeNo)) {
            throw ApiException.invalid("결재자를 다시 고르세요.")
        }
        // 본인 확인 — 자리를 비운 화면에서 남이 요청하지 못하게. 틀린 횟수는 로그인과 합산 (§4-12-1 · §4-9)
        checkPassword(ctx, envelopes.open(body.sealed, "/api/pii-access/request")["password"].orEmpty())
        jdbc
            .sql(
                "INSERT INTO bo_access_request (kind, target, requester, requester_employee_no, requester_dept_code, approver, status, requested_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ${DbTime.NOW})",
            ).params(kind.name, body.target, s.loginId, s.employeeNo, s.deptCode, approver.loginId)
            .update()
        val id = jdbc.sql("SELECT last_insert_rowid()").query(Long::class.java).single()
        access.history(id, "REQUEST", s.loginId, body.target, """{"kind":"${kind.name}","approver":"${approver.loginId}"}""")
        return mapOf("message" to "권한을 요청했습니다. 결재가 끝나면 사용할 수 있습니다.", "id" to id.toString())
    }

    @BackofficeApi(minRole = [MinRole.APPROVER], action = "PII_ACCESS_APPROVE")
    @PostMapping("/api/pii-access/approve")
    fun approve(
        @org.springframework.web.bind.annotation.RequestBody body: Decide,
        req: HttpServletRequest,
    ) = decide(body, req, approve = true)

    @BackofficeApi(minRole = [MinRole.APPROVER], action = "PII_ACCESS_REJECT")
    @PostMapping("/api/pii-access/reject")
    fun reject(
        @org.springframework.web.bind.annotation.RequestBody body: Decide,
        req: HttpServletRequest,
    ) = decide(body, req, approve = false)

    /**
     * 같은 사람의 사번인가 — 표기만 다른 사번(전각 · 붙임표 · 빈칸 · 대소문자 · 앞의 0 · 폭 없는 글자)도 같다고 본다 (보안 스캔, 2026-12-11).
     * 본인 결재를 막는 판정이라 넓게 같다고 보는 쪽이 안전하다
     */
    private fun samePerson(
        a: String,
        b: String,
    ) = canonicalEmployeeNo(a).let { it.isNotEmpty() && it == canonicalEmployeeNo(b) }

    private fun canonicalEmployeeNo(v: String): String =
        java.text.Normalizer
            .normalize(v, java.text.Normalizer.Form.NFKC)
            .filter(Char::isLetterOrDigit)
            .uppercase()
            .replace(Regex("(?<![0-9])0+(?=[0-9])"), "")

    /** 결재는 지정된 결재자만 — 결재할 내용에는 개인정보가 없다 (§4-17) */
    private fun decide(
        body: Decide,
        req: HttpServletRequest,
        approve: Boolean,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val s = ctx.sessionInfo!!
        val id = body.id.toLongOrNull() ?: throw ApiException.invalid("요청 번호가 올바르지 않습니다.")
        val row = find(id) ?: throw ApiException.notFound()
        if (row.approver != s.loginId) throw ApiException.denied("이 요청의 결재자가 아닙니다.")
        // 요청 뒤에 결재자 계정의 사번이 요청자와 같아졌어도 결재하지 못한다 — 본인 결재 금지는 ID 가 아니라 사람 기준이다
        if (approve && samePerson(s.employeeNo, row.requesterEmployeeNo)) throw ApiException.denied("본인이 요청한 건은 결재할 수 없습니다.")
        if (row.status != "PENDING") throw ApiException.invalid("이미 결재한 요청입니다.")
        // 본인 확인 — 자리를 비운 화면에서 남이 결재하지 못하게. 틀린 횟수는 로그인과 합산 (§4-12-1 · §4-9)
        checkPassword(ctx, envelopes.open(body.sealed, if (approve) "/api/pii-access/approve" else "/api/pii-access/reject")["password"].orEmpty())
        val n =
            if (approve) {
                jdbc
                    .sql(
                        "UPDATE bo_access_request SET status = 'APPROVED', decided_at = ${DbTime.NOW}, expires_at = ${DbTime.plusSeconds(APPROVAL_DAYS * 86400)} " +
                            "WHERE id = ? AND status = 'PENDING'",
                    ).param(id)
                    .update()
            } else {
                jdbc.sql("UPDATE bo_access_request SET status = 'REJECTED', decided_at = ${DbTime.NOW} WHERE id = ? AND status = 'PENDING'").param(id).update()
            }
        if (n != 1) throw ApiException.invalid("이미 결재한 요청입니다.")
        access.history(id, if (approve) "APPROVE" else "REJECT", s.loginId, row.target, """{"requester":"${row.requester}"}""")
        return mapOf("message" to if (approve) "승인했습니다." else "반려했습니다.")
    }

    /** 볼 수 있는 범위 — 요청자는 자기 것, 결재자는 자기에게 지정된 것, owner 이상은 전부 (§4-20). 만료는 화면에서 상태로 보인다 */
    @BackofficeApi(minRole = [MinRole.USER, MinRole.APPROVER])
    @PostMapping("/api/pii-access/list")
    fun list(
        @org.springframework.web.bind.annotation.RequestBody body: ListRequest,
        req: HttpServletRequest,
    ): Page<Row> {
        Page.check(body.page, body.size)
        val ctx = RequestContext.of(req)
        val (where, params) = scope(ctx)
        val status = body.status?.takeIf { it in setOf("PENDING", "APPROVED", "REJECTED", "EXPIRED") }
        val statusSql =
            when (status) {
                null -> ""
                "EXPIRED" -> " AND status = 'APPROVED' AND expires_at <= ${DbTime.NOW}"
                "APPROVED" -> " AND status = 'APPROVED' AND expires_at > ${DbTime.NOW}"
                else -> " AND status = '$status'"
            }
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_access_request WHERE $where$statusSql")
                .params(params)
                .query(Long::class.java)
                .single()
        val page = body.page.coerceAtLeast(1)
        val rows =
            jdbc
                .sql(
                    "SELECT id, kind, target, requester, requester_employee_no, approver, " +
                        "CASE WHEN status = 'APPROVED' AND expires_at <= ${DbTime.NOW} THEN 'EXPIRED' ELSE status END, requested_at, decided_at, expires_at " +
                        "FROM bo_access_request WHERE $where$statusSql ORDER BY id DESC LIMIT ? OFFSET ?",
                ).params(params + listOf(body.size, (page - 1) * body.size))
                .query { rs, _ ->
                    Row(
                        rs.getLong(1).toString(),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getString(7),
                        rs.getString(8),
                        rs.getString(9),
                        rs.getString(10),
                    )
                }.list()
        return Page(rows, page, body.size, total.toInt())
    }

    data class HistoryRow(
        val id: String,
        val requestId: String?,
        val event: String,
        val actor: String,
        val target: String,
        val detail: String,
        val at: String,
    )

    /** 이 메뉴의 업무 기록 — 요청 · 승인 · 반려 · 원문 조회 · 노출 항목별 건수 (§4-19) */
    @BackofficeApi(minRole = [MinRole.USER, MinRole.APPROVER])
    @PostMapping("/api/pii-access/history")
    fun history(
        @org.springframework.web.bind.annotation.RequestBody body: ListRequest,
        req: HttpServletRequest,
    ): Page<HistoryRow> {
        Page.check(body.page, body.size)
        val ctx = RequestContext.of(req)
        val owner = ctx.role == Role.OWNER || ctx.role == Role.PRIMARY_OWNER
        val where =
            if (owner) {
                "1 = 1"
            } else {
                "(h.actor = ? OR r.requester = ? OR r.approver = ?)"
            }
        val params: List<Any> = if (owner) emptyList() else List(3) { ctx.actor }
        val base = "FROM bo_access_history h LEFT JOIN bo_access_request r ON r.id = h.request_id WHERE $where"
        val total =
            jdbc
                .sql("SELECT COUNT(*) $base")
                .params(params)
                .query(Long::class.java)
                .single()
        val page = body.page.coerceAtLeast(1)
        val rows =
            jdbc
                .sql("SELECT h.id, h.request_id, h.event, h.actor, h.target, h.detail, h.at $base ORDER BY h.id DESC LIMIT ? OFFSET ?")
                .params(params + listOf(body.size, (page - 1) * body.size))
                .query { rs, _ ->
                    HistoryRow(rs.getLong(1).toString(), rs.getObject(2)?.toString(), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7))
                }.list()
        return Page(rows, page, body.size, total.toInt())
    }

    data class RevealAuth(
        val api: String = "",
        /**
         * 대상 API 의 요청 본문 사본 — 회원번호 같은 개인정보 검색 값이 들어 있을 수 있어 감사 로그에는 통째로 가린다.
         * 해시로 남기지 않는다 — 자리 수가 정해진 검색 값은 해시를 대입해 되찾을 수 있다 (보안 스캔 F14, 2026-12-17)
         */
        @Pii(PiiType.FREE_FORM) val query: String = "",
        val sealed: Sealed? = null,
    )

    /**
     * 원문 보기 — 비밀번호를 다시 확인하고 그 세션 · 그 API · 그 조회에 묶인 1회 권한(1분)을 준다 (§4-2 · §4-7 · §4-8).
     * 사용자는 그 화면의 접근 권한이 있어야 한다 (§4-11). 결재자 · 감사인은 원문을 볼 수 없다 (§4-10).
     * 비밀번호를 틀린 횟수는 로그인과 합산한다 (§4-9).
     */
    @BackofficeApi(minRole = [MinRole.USER], action = "PII_VIEW_AUTH")
    @PostMapping("/api/pii/auth")
    fun revealAuth(
        @org.springframework.web.bind.annotation.RequestBody body: RevealAuth,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val s = ctx.sessionInfo!!
        val screen = catalog.find(body.api)?.screen ?: throw ApiException.invalid("개인정보 화면의 API 가 아닙니다.")
        if (ctx.role == Role.USER && !access.hasValid(AccessRequests.Kind.PII_VIEW, screen, s)) {
            val expired = access.hasExpired(AccessRequests.Kind.PII_VIEW, screen, s)
            throw ApiException(
                403,
                if (expired) "PII_ACCESS_EXPIRED" else "PII_ACCESS_REQUIRED",
                if (expired) "권한이 만료되었습니다. 다시 요청하세요." else "이 화면의 개인정보 보기 권한이 없습니다. 권한을 요청하세요.",
                "DENIED",
                mapOf("target" to screen),
            )
        }
        checkPassword(ctx, envelopes.open(body.sealed, "/api/pii/auth")["password"].orEmpty())
        val (token, raw) = Randoms.token()
        jdbc
            .sql("INSERT INTO bo_pii_reveal (token, session_hash, api, query_hash, expires_at) VALUES (?, ?, ?, ?, ${DbTime.plusSeconds(REVEAL_SECONDS)})")
            .params(Digests.sha384(raw), s.idHash, body.api, Digests.sha384(body.query.toByteArray(Charsets.UTF_8)))
            .update()
        return mapOf("token" to token)
    }

    /** 본인 비밀번호 다시 확인 — 공용 [PasswordConfirm] (docs/07. 개인정보 처리.md §4-12-1) */
    private fun checkPassword(
        ctx: RequestContext,
        password: String,
    ) = passwordConfirm.check(ctx, password)

    private fun find(id: Long): Row? =
        jdbc
            .sql("SELECT id, kind, target, requester, requester_employee_no, approver, status, requested_at, decided_at, expires_at FROM bo_access_request WHERE id = ?")
            .param(id)
            .query { rs, _ ->
                Row(
                    rs.getLong(1).toString(),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getString(8),
                    rs.getString(9),
                    rs.getString(10),
                )
            }.optional()
            .orElse(null)

    private fun scope(ctx: RequestContext): Pair<String, List<Any>> =
        when (ctx.role) {
            Role.OWNER, Role.PRIMARY_OWNER -> "1 = 1" to emptyList()
            Role.APPROVER -> "approver = ?" to listOf(ctx.actor)
            else -> "requester = ?" to listOf(ctx.actor)
        }

    companion object {
        /** 접근 권한 유효 기간 90일 (§4-14) */
        const val APPROVAL_DAYS = 90L

        /** 1회 권한 1분 (§4-8) */
        const val REVEAL_SECONDS = 60L
    }
}
