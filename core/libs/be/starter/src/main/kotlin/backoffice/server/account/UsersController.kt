package backoffice.server.account

import backoffice.crypto.Randoms
import backoffice.crypto.password.PasswordHasher
import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.access.IpBlockList
import backoffice.server.auth.MinRole
import backoffice.server.auth.PasswordRule
import backoffice.server.auth.Role
import backoffice.server.auth.Sessions
import backoffice.server.config.BackofficeProperties
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 사용자관리 메뉴 — owner 이상 (docs/06. 사용자 관리.md · docs/05. 계정 그룹.md §3).
 * 자기와 같거나 높은 등급은 만들지도 · 건드리지도 못한다 (§3-6). primary-owner 등급은 화면에서 주거나 빼앗을 수 없다 (§3-8).
 * 계정을 만들고 · 바꾸고 · 지우고 · 잠그는 기록에는 계정 정보 전체를 함께 남긴다 (docs/09. 감사 로그/01. 요구사항.md §3-4).
 */
@RestController
class UsersController(
    private val accounts: Accounts,
    private val hasher: PasswordHasher,
    private val sessions: Sessions,
    private val device: DeviceInfo,
    private val jdbc: JdbcClient,
    private val props: BackofficeProperties,
    private val ipBlocks: IpBlockList,
    private val policy: AccountPolicy,
) {
    data class ListRequest(
        /** 이름이 들어올 수 있어 감사 기록에는 가려 남긴다 (보안 점검 2026-12-22) */
        @Pii(PiiType.FREE_FORM) val q: String? = null,
        val deptCode: String? = null,
        val role: String? = null,
        val state: String? = null,
        val overseas: Boolean = false,
        /** 정렬 칸 — [SORTS] 중 하나, 비우면 ID 순 (docs/06. 사용자 관리.md §4-9-1) */
        val sort: String? = null,
        /** `asc` · `desc` */
        val dir: String? = null,
        val page: Int = 1,
        val size: Int = 10,
    )

    data class Login(
        val at: String,
        val ip: String?,
        val browser: String?,
        val os: String?,
        val country: String?,
    )

    /** 계정 목록의 칸 (docs/06. 사용자 관리.md §4-4) — 이름은 가리지 않는다 (사용자 결정, 2026-12-22) */
    data class Row(
        val loginId: String,
        val name: String,
        val employeeNo: String,
        val deptCode: String,
        val role: String,
        val roleValid: Boolean,
        val status: String,
        val lockedReason: String?,
        val online: Boolean,
        val passwordChangedAt: String,
        val passwordExpiring: Boolean,
        val createdAt: String,
        val createdBy: String,
        val login: Login?,
        val login2: Login?,
        /** 잠기지 않았고 [AccountPolicy.dormantWarnDays] 일 넘게 로그인하지 않음 — 그 날수. 아니면 null (docs/06. 사용자 관리.md §2-1) */
        val inactiveDays: Long?,
        /** 최근 로그인 IP 가 지금 차단 IP 목록에 있다 — 그 IP 에서는 접속하지 못한다 (docs/01. 접근 통제.md §2) */
        val ipBlocked: Boolean,
        /**
         * backoffice 에 없는 ID 로 5회 실패해 막힌 줄 — 계정이 아니다. 계정 칸은 비어 있고 [failedCount] · [blockedAt] 만 있다.
         * 같은 목록에서 보고 푼다 (docs/06. 사용자 관리.md §1-3, 사용자 결정 2026-11-26 — 전: 따로 된 '로그인 막힌 ID' 카드)
         */
        val unknown: Boolean = false,
        val failedCount: Int? = null,
        val blockedAt: String? = null,
    )

    /** 찾기 — ID · 이름(일부) · 사번은 검색창 하나로, 나머지는 골라 보기 (§4-9) */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/users/list")
    fun list(
        @RequestBody body: ListRequest,
    ): Page<Row> {
        Page.checkSize(body.size)
        val online = sessions.onlineIds()
        val q =
            body.q
                ?.trim()
                ?.lowercase()
                .orEmpty()
        val rows =
            accounts
                .all()
                .asSequence()
                .filter { q.isEmpty() || q in it.loginId || q in it.name.lowercase() || q in it.employeeNo.lowercase() }
                .filter { body.deptCode.isNullOrBlank() || it.deptCode.equals(body.deptCode.trim(), ignoreCase = true) }
                .filter { body.role.isNullOrBlank() || it.role.name == body.role }
                .filter {
                    when (body.state) {
                        "LOCKED" -> it.lockedReason != null
                        "ISSUED" -> it.status == Account.STATUS_ISSUED
                        "ONLINE" -> it.loginId in online
                        "EXPIRING" -> expiring(it)
                        "INACTIVE" -> inactiveDays(it) != null
                        "IP_BLOCKED" -> ipBlocked(it)
                        "UNKNOWN_BLOCKED" -> false
                        else -> true
                    }
                }.filter { !body.overseas || listOfNotNull(it.login?.country, it.login2?.country).any { c -> c != "KR" } }
                .map { row(it, online) }
                .toList()
                .plus(blockedRows(body, q))
                .let { sorted(it, body.sort, body.dir) }
        val page = Page.check(body.page, body.size)
        return Page(rows.drop((page - 1) * body.size).take(body.size), page, body.size, rows.size)
    }

    data class CreateRequest(
        val loginId: String = "",
        val employeeNo: String = "",
        @Pii(PiiType.NAME_KO) val name: String = "",
        val deptCode: String = "",
        val role: String = "USER",
    )

    data class Issued(
        val account: Row,
        val tempPassword: String,
    )

    /** 계정 생성 — 임시 비밀번호 8자리를 한 번만 보여 준다. 응답 외의 곳에 남기지 않는다 (docs/04. 비밀번호.md §5) */
    @BackofficeApi(minRole = [MinRole.OWNER], action = "ACCOUNT_CREATE")
    @PostMapping("/api/users/create")
    fun create(
        @RequestBody body: CreateRequest,
        req: HttpServletRequest,
    ): Issued {
        val ctx = RequestContext.of(req)
        PasswordRule.newIdViolation(body.loginId)?.let { throw ApiException.invalid(it) }
        if (listOf(body.employeeNo, body.name, body.deptCode).any {
                !backoffice.server.web.Visible
                    .has(it)
            }
        ) {
            throw ApiException.invalid("사번 · 이름 · 부서 코드를 입력하세요.")
        }
        Account.checkLengths(body.employeeNo.trim(), body.name.trim(), body.deptCode.trim())
        if (body.deptCode.trim().equals(Account.PRIMARY_OWNER_DEPT, ignoreCase = true)) throw ApiException.invalid("쓸 수 없는 부서 코드입니다.")
        val role = role(body.role)
        checkRank(ctx, role)
        val temp = Randoms.tempPassword()
        val id = PasswordRule.normalizeId(body.loginId)
        try {
            accounts.insert(id, hasher.hash(temp), role, body.employeeNo.trim(), body.name.trim(), body.deptCode.trim(), ctx.actor, props.login.tempPasswordHours)
        } catch (_: DataIntegrityViolationException) {
            throw ApiException.invalid("이미 있는 ID 입니다.")
        }
        val a = accounts.find(id)!!
        ctx.account = a.snapshot()
        return Issued(row(a, emptySet()), temp)
    }

    data class Target(
        val loginId: String = "",
    )

    data class RoleChange(
        val loginId: String = "",
        val role: String = "",
    )

    /** 등급 변경 — 지금 · 바꾼 뒤 등급이 모두 자기보다 낮아야 하고, 자기 등급은 못 바꾼다 (§3-5 ~ §3-7). 세션을 끊는다 (03 §6-26) */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/users/role")
    fun changeRole(
        @RequestBody body: RoleChange,
        req: HttpServletRequest,
    ): Row {
        val ctx = RequestContext.of(req)
        val a = target(ctx, body.loginId)
        val role = role(body.role)
        checkRank(ctx, role)
        accounts.changeRole(a.loginId, role)
        sessions.endFor(a.loginId, Sessions.EndReason.ROLE_CHANGED)
        return done(ctx, a.loginId)
    }

    /** 잠금 해제 — 기록의 `request` 에 풀기 전 사유(`prevReason`)를 함께 남긴다 (docs/09. 감사 로그/02. 레코드.md §2-27) */
    @BackofficeApi(minRole = [MinRole.OWNER], action = AccountLocks.UNLOCK)
    @PostMapping("/api/users/unlock")
    fun unlock(
        @RequestBody body: Target,
        req: HttpServletRequest,
    ): Row = unlock(RequestContext.of(req), body.loginId)

    /** 잠금 해제 — 사용자 관리와 잠금 해제 요청 승인(UnlockRequestController)이 함께 쓴다. 등급 규칙(§3-6 · §3-7)도 같다 */
    fun unlock(
        ctx: RequestContext,
        loginId: String,
        extra: Map<String, String> = emptyMap(),
    ): Row {
        val a = target(ctx, loginId)
        ctx.requestBody = linkedMapOf("loginId" to a.loginId, "prevReason" to a.lockedReason) + extra
        accounts.unlock(a.loginId)
        return done(ctx, a.loginId)
    }

    /** 관리자 잠금 — 세션을 끊는다 (docs/03. 로그인.md §6-26). 기록은 `ACCOUNT_LOCK` · 사유 `ADMIN` (docs/09. 감사 로그/02. 레코드.md §2-26) */
    @BackofficeApi(minRole = [MinRole.OWNER], action = AccountLocks.LOCK)
    @PostMapping("/api/users/lock")
    fun lock(
        @RequestBody body: Target,
        req: HttpServletRequest,
    ): Row {
        val ctx = RequestContext.of(req)
        val a = target(ctx, body.loginId)
        ctx.requestBody = linkedMapOf("loginId" to a.loginId, "reason" to Account.LOCK_ADMIN)
        accounts.lock(a.loginId, Account.LOCK_ADMIN)
        accounts.closePendingApprovals(a.loginId)
        sessions.endFor(a.loginId, Sessions.EndReason.LOCKED)
        return done(ctx, a.loginId)
    }

    /** 비밀번호 초기화 — 임시 비밀번호 발급, 상태 `발급`, 세션을 끊는다 (docs/04. 비밀번호.md §5 · docs/05. 계정 그룹.md §3-4) */
    @BackofficeApi(minRole = [MinRole.OWNER], action = "PASSWORD_RESET")
    @PostMapping("/api/users/reset-password")
    fun resetPassword(
        @RequestBody body: Target,
        req: HttpServletRequest,
    ): Issued {
        val ctx = RequestContext.of(req)
        val a = target(ctx, body.loginId)
        val temp = Randoms.tempPassword()
        accounts.resetPassword(a.loginId, hasher.hash(temp), props.login.tempPasswordHours)
        sessions.endFor(a.loginId, Sessions.EndReason.PASSWORD_RESET)
        val row = done(ctx, a.loginId)
        return Issued(row, temp)
    }

    /** 삭제 — 행을 지운다. 기록에는 지우기 전의 정보 (docs/06. 사용자 관리.md §3-3 · docs/09. 감사 로그/02. 레코드.md §1-10) */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/users/delete")
    fun delete(
        @RequestBody body: Target,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val a = target(ctx, body.loginId)
        ctx.account = a.snapshot()
        accounts.delete(a.loginId)
        sessions.endFor(a.loginId, Sessions.EndReason.DELETED)
        return mapOf("deleted" to a.loginId)
    }

    /** 강제 종료 — 자기보다 낮은 등급에만 (docs/05. 계정 그룹.md §3-11) */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/users/terminate")
    fun terminate(
        @RequestBody body: Target,
        req: HttpServletRequest,
    ): Map<String, Boolean> {
        val ctx = RequestContext.of(req)
        val id = PasswordRule.normalizeId(body.loginId)
        val a = accounts.find(id)
        if (a != null) {
            target(ctx, id)
        } else if (ctx.role == null) {
            throw ApiException.denied()
        }
        return mapOf("terminated" to sessions.endFor(id, Sessions.EndReason.ADMIN))
    }

    data class Blocked(
        val loginId: String,
        val failedCount: Int,
        val blockedAt: String,
    )

    /** 로그인 막힌 ID — backoffice 에 없는 ID 로 5회 실패해 막힌 것 (docs/06. 사용자 관리.md §1-3) */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/users/blocked/list")
    fun blocked(): List<Blocked> =
        jdbc
            .sql("SELECT login_id, failed_count, blocked_at FROM bo_unknown_login WHERE blocked_at IS NOT NULL ORDER BY blocked_at DESC")
            .query { rs, _ -> Blocked(rs.getString(1), rs.getInt(2), rs.getString(3)) }
            .list()

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/users/blocked/unblock")
    fun unblock(
        @RequestBody body: Target,
    ): Map<String, Boolean> {
        val n = jdbc.sql("DELETE FROM bo_unknown_login WHERE login_id = ?").param(PasswordRule.normalizeId(body.loginId)).update()
        if (n == 0) throw ApiException.notFound()
        return mapOf("unblocked" to true)
    }

    private fun role(name: String): Role =
        runCatching { Role.valueOf(name) }.getOrNull()?.takeIf { it != Role.PRIMARY_OWNER }
            ?: throw ApiException.invalid("고를 수 없는 등급입니다.")

    /** 자기보다 낮은 등급만 (§3-6 · §3-9) */
    private fun checkRank(
        ctx: RequestContext,
        role: Role,
    ) {
        val me = ctx.role ?: throw ApiException.denied()
        if (!me.outranks(role)) throw ApiException.denied("자기와 같거나 높은 등급은 다룰 수 없습니다.")
    }

    /** 대상 계정 — 자기 자신 · 같거나 높은 등급은 건드리지 못한다 (§3-6 · §3-7) */
    fun target(
        ctx: RequestContext,
        loginId: String,
    ): Account {
        val a = accounts.find(PasswordRule.normalizeId(loginId)) ?: throw ApiException.notFound()
        if (a.loginId == ctx.actor) throw ApiException.denied("자기 계정은 여기서 바꿀 수 없습니다.")
        checkRank(ctx, a.role)
        return a
    }

    private fun done(
        ctx: RequestContext,
        loginId: String,
    ): Row {
        val a = accounts.find(loginId)!!
        ctx.account = a.snapshot()
        return row(a, sessions.onlineIds())
    }

    /**
     * 정렬 — 걸러 낸 전체에서 정렬한 뒤 쪽을 나눈다(쪽마다 따로 정렬하지 않는다). 값이 없는 줄은 방향과 상관없이 맨 뒤, 같으면 ID 순.
     * 이름은 정렬하지 않는다 — 화면에는 가려서 보이므로 순서로 원문을 짐작하게 하지 않는다
     */
    private fun sorted(
        rows: List<Row>,
        sort: String?,
        dir: String?,
    ): List<Row> {
        if (sort.isNullOrBlank()) return rows
        val byColumn = SORTS[sort] ?: throw ApiException.invalid("정렬할 수 없는 칸입니다.")
        // 막힌 ID 줄은 계정 칸이 비어 있다 — ID · 계정 상태 밖의 칸에서는 값이 없는 줄로 본다
        val key = { r: Row -> if (r.unknown && sort != "loginId" && sort != "state") null else byColumn(r) }
        if (dir != null && dir != "asc" && dir != "desc") throw ApiException.invalid("정렬 방향은 asc 또는 desc 입니다.")
        val (present, missing) = rows.partition { key(it) != null }
        val byKey = compareBy<Row> { key(it) }
        val ordered = present.sortedWith((if (dir == "desc") byKey.reversed() else byKey).thenBy { it.loginId })
        return ordered + missing.sortedBy { it.loginId }
    }

    /** 막힌 ID 줄 — 골라 보기가 계정 칸(부서 · 등급 · 해외 접속)을 쓰면 넣지 않는다. 상태는 전체 · 로그인 막힌 ID 일 때만 */
    private fun blockedRows(
        body: ListRequest,
        q: String,
    ): List<Row> {
        if (!body.deptCode.isNullOrBlank() || !body.role.isNullOrBlank() || body.overseas) return emptyList()
        if (!body.state.isNullOrBlank() && body.state != "UNKNOWN_BLOCKED") return emptyList()
        return blocked()
            .filter { q.isEmpty() || q in it.loginId }
            .map { Row(it.loginId, "", "", "", "", true, "UNKNOWN", null, false, "", false, "", "", null, null, null, false, true, it.failedCount, it.blockedAt) }
    }

    private fun expiring(a: Account) = policy.passwordExpiring(a)

    /** 장기 미사용 표시 날수 — 판정은 AccountPolicy 한 곳 */
    private fun inactiveDays(a: Account): Long? = policy.inactiveDays(a)

    private fun ipBlocked(a: Account) = a.login?.ip?.let { ipBlocks.isBlocked(it) } ?: false

    companion object {
        /** 계정 상태의 무게 — 클수록 먼저 봐야 한다: 로그인 막힌 ID > 잠김 > IP 차단 > 장기 미사용 > 임시 비밀번호 발급 > 정상 */
        private fun stateRank(r: Row): Int =
            when {
                r.unknown -> 5
                r.lockedReason != null -> 4
                r.ipBlocked -> 3
                r.inactiveDays != null -> 2
                r.status == Account.STATUS_ISSUED -> 1
                else -> 0
            }

        /** 정렬할 수 있는 칸 → 값. 시각은 ISO-8601 문자열이라 글자 순이 시간 순이다 */
        val SORTS: Map<String, (Row) -> Comparable<*>?> =
            mapOf(
                "loginId" to { r -> r.loginId },
                "employeeNo" to { r -> r.employeeNo },
                "deptCode" to { r -> r.deptCode.lowercase() },
                "role" to { r -> runCatching { Role.valueOf(r.role).rank }.getOrNull() },
                "state" to { r -> stateRank(r) },
                "passwordChangedAt" to { r -> r.passwordChangedAt },
                "createdAt" to { r -> r.createdAt },
                "login" to { r -> r.login?.at },
                "login2" to { r -> r.login2?.at },
            )
    }

    private fun row(
        a: Account,
        online: Set<String>,
    ): Row {
        fun trace(t: LoginTrace?) = t?.let { device.parse(it.ua).let { d -> Login(it.at, it.ip, d?.browser, d?.os, it.country) } }
        return Row(
            a.loginId,
            a.name,
            a.employeeNo,
            a.deptCode,
            a.role.name,
            a.roleValid,
            a.status,
            a.lockedReason,
            a.loginId in online,
            a.passwordChangedAt,
            expiring(a),
            a.createdAt,
            a.createdBy,
            trace(a.login),
            trace(a.login2),
            inactiveDays(a),
            ipBlocked(a),
        )
    }
}
