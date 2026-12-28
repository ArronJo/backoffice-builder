package backoffice.server.dashboard

import backoffice.server.account.Account
import backoffice.server.account.Accounts
import backoffice.server.account.SignupController
import backoffice.server.account.UnlockRequestController
import backoffice.server.audit.Alerts
import backoffice.server.auth.MinRole
import backoffice.server.auth.Role
import backoffice.server.auth.Sessions
import backoffice.server.db.DbTime
import backoffice.server.web.BackofficeApi
import backoffice.server.web.BeforeTx
import backoffice.server.web.MenuCatalog
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.ObjectProvider
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * 대시보드 — 등급마다 다르게 (docs/16. 화면.md §2). 화면은 이 응답 하나로 첫 화면 · 메뉴 · 공통 정보를 그린다.
 * 업무 메뉴는 쓸 수 있는 기능이 하나라도 있을 때만 보인다 (docs/14. 빌더 구조.md §6-5).
 */
@RestController
class DashboardController(
    private val accounts: Accounts,
    private val sessions: Sessions,
    private val alerts: Alerts,
    private val jdbc: JdbcClient,
    private val menus: ObjectProvider<MenuCatalog>,
    private val settings: SettingsController,
    private val device: backoffice.server.account.DeviceInfo,
    private val policy: backoffice.server.account.AccountPolicy,
    private val history: backoffice.server.access.LoginHistory,
    private val layout: DashboardLayout,
) : BeforeTx {
    data class Me(
        val loginId: String,
        val role: String?,
        val kind: String,
        val mustChangePassword: Boolean,
        val passwordDaysLeft: Long?,
        val passwordExpiring: Boolean,
        /** 고른 아바타 — 없으면 null (화면이 기본 모양을 그린다). docs/16. 화면.md §1-6 */
        val avatar: String?,
    )

    data class MenuView(
        val id: String,
        val name: String,
        val order: Int,
        val features: List<String>,
        val approval: List<String>,
        /** 대시보드 카드가 있고 이 사람이 목록을 볼 수 있다 — 카드는 `/api/<id>/dashboard` 로 받는다 (docs/14. 빌더 구조.md §6-14) */
        val dashboard: Boolean = false,
    )

    data class Common(
        val loginAt: String?,
        val previousLoginAt: String?,
        val secondPreviousLoginAt: String?,
        val failuresBeforeLogin: Int,
        val sessionRemaining: Long,
        val absoluteRemaining: Long,
        /** 이번 · 직전 · 전전 로그인의 IP · 브라우저 · OS · 나라 — 본인 확인용 (docs/16. 화면.md §2-9) */
        val logins: List<backoffice.server.account.UsersController.Login?> = emptyList(),
        /** 직전 로그인에서 최근 90일의 다른 로그인에 없던 항목(`IP` · `브라우저` · `OS`). 비어 있으면 평소와 같다 — 화면은 로그인 뒤 팝업으로 알린다 (§2-9) */
        val unusual: List<String> = emptyList(),
    )

    data class Approval(
        val id: String,
        val kind: String,
        val target: String,
        val requester: String,
        val requesterEmployeeNo: String,
        val status: String,
        val requestedAt: String,
        val decidedAt: String?,
        val expiresAt: String?,
        val longWaiting: Boolean,
    )

    /** 기간별 접속 — users 는 서로 다른 ID 수, logins 는 로그인 성공 횟수(같은 ID 중복 포함). docs/16. 화면.md §2-11 */
    data class LoginStat(
        val period: String,
        val users: Long,
        val logins: Long,
    )

    /**
     * 차트의 한 칸 — 그 칸 값과 처음 칸부터 그 칸까지의 누적. 누적 사용자는 서로 다른 ID 수라 칸마다 더한 값이 아니다 (docs/16. 화면.md §2-11).
     * key 는 주간 차트면 날짜(YYYY-MM-DD), 연간 차트면 달(YYYY-MM)
     */
    data class LoginPoint(
        val key: String,
        val users: Long,
        val logins: Long,
        val totalUsers: Long,
        val totalLogins: Long,
    )

    /** 접속 통계 셋 — [before] 가 트랜잭션 전에 센다 */
    data class LoginCharts(
        val stats: List<LoginStat>,
        val week: List<LoginPoint>,
        val year: List<LoginPoint>,
    )

    data class Dashboard(
        val me: Me,
        val menus: List<MenuView>,
        val common: Common,
        val alerts: List<Alerts.Alert>,
        val counts: Map<String, Long>,
        val pendingApprovals: List<Approval>,
        val recentDecisions: List<Approval>,
        val myRequests: List<Approval>,
        /** 이 사람이 고를 수 있는 아바타 */
        val avatars: List<String>,
        /** owner 이상만 — 아니면 빈 목록 */
        val loginStats: List<LoginStat>,
        /** owner 이상만 — 이번 주 월요일부터 오늘까지 하루씩 */
        val loginWeek: List<LoginPoint>,
        /** owner 이상만 — 올해 1월부터 이번 달까지 한 달씩 */
        val loginYear: List<LoginPoint>,
        /** 저장한 카드 순서 · 보이기 — 없으면 null(등급별 기본 구성). docs/16. 화면.md §2-8 */
        val layout: List<DashboardLayout.Item>?,
    )

    private fun loginCharts() = LocalDate.now(SEOUL).let { LoginCharts(loginStats(it), loginWeek(it), loginYear(it)) }

    /** 1년 치 로그인 기록을 세는 일이라 트랜잭션 전에 한다 — 안에서 하면 세는 동안 다른 모든 쓰기가 밀린다. 보여 줄지는 [dashboard] 가 정한다 */
    override fun before(
        ctx: RequestContext,
        admitted: Boolean,
    ) {
        if (!admitted || ctx.path != PATH) return
        val s = ctx.sessionInfo?.takeUnless { it.isAd } ?: return
        if (accounts.find(s.loginId)?.let { MinRole.OWNER.allows(it.role) } == true) ctx.loginCharts = loginCharts()
    }

    @BackofficeApi(minRole = [MinRole.ANY], passwordChange = true)
    @PostMapping(PATH)
    fun dashboard(req: HttpServletRequest): Dashboard {
        val ctx = RequestContext.of(req)
        val s = ctx.sessionInfo!!
        val role = ctx.role
        val account = if (s.isAd) null else accounts.find(s.loginId)
        val me =
            Me(
                s.loginId,
                role?.name,
                s.kind,
                account?.let { policy.mustChangePassword(it) } ?: false,
                account?.let { policy.passwordDaysLeft(it) },
                account?.let { policy.passwordExpiring(it) } ?: false,
                settings.avatarOf(s.loginId, role),
            )
        val (rem, abs) = sessions.remaining(s.idHash) ?: (0L to 0L)

        fun trace(t: backoffice.server.account.LoginTrace?) =
            t?.let {
                device.parse(it.ua).let { d ->
                    backoffice.server.account.UsersController
                        .Login(it.at, it.ip, d?.browser, d?.os, it.country)
                }
            }
        val common =
            Common(
                account?.login?.at,
                account?.login2?.at,
                account?.login3?.at,
                account?.failuresBeforeLogin ?: 0,
                rem,
                abs,
                listOf(trace(account?.login), trace(account?.login2), trace(account?.login3)),
                trace(account?.login2)?.let { p -> history.unusual(s.loginId, p.ip, p.browser, p.os) } ?: emptyList(),
            )
        // 임시 비밀번호 상태에서는 변경 외의 기능을 쓸 수 없다 (docs/04. 비밀번호.md §5-4) — 메뉴뿐 아니라 관리 현황 · 결재도 비운다
        val active = if (me.mustChangePassword) null else role
        val owner = active == Role.OWNER || active == Role.PRIMARY_OWNER
        val menuViews =
            if (role == null || me.mustChangePassword) {
                emptyList()
            } else {
                menus
                    .orderedStream()
                    .flatMap { it.menus().stream() }
                    .toList()
                    .map { m ->
                        val usable = m.features.filter { (_, f) -> f.minRole.allows(role) }
                        MenuView(m.id, m.name, m.order, usable.keys.sorted(), usable.filter { it.value.approval }.keys.sorted(), m.dashboard && "list" in usable)
                    }.filter { it.features.isNotEmpty() }
                    .sortedBy { it.order }
            }
        val counts = mutableMapOf<String, Long>()
        if (owner) {
            counts["locked"] = jdbc.sql("SELECT COUNT(*) FROM bo_account WHERE locked_reason IS NOT NULL").query(Long::class.java).single()
            counts["blocked"] = jdbc.sql("SELECT COUNT(*) FROM bo_unknown_login WHERE blocked_at IS NOT NULL").query(Long::class.java).single()
            counts["online"] = sessions.onlineIds().size.toLong()
            // 디바이스 관리의 IP 차단 요청 — 확인 대기 (docs/01. 접근 통제.md §2-9)
            counts["ipRequests"] = jdbc.sql("SELECT COUNT(*) FROM bo_ip_block_request WHERE status = 'PENDING'").query(Long::class.java).single()
            // 잠금 해제 요청 — 7일 지난 대기는 만료로 본다 (docs/03. 로그인.md §2-8-1)
            counts["unlockRequests"] =
                jdbc
                    .sql(
                        "SELECT COUNT(*) FROM bo_unlock_request WHERE status = 'PENDING' AND requested_at >= " +
                            DbTime.minusDays(UnlockRequestController.EXPIRE_DAYS),
                    ).query(Long::class.java)
                    .single()
        }
        // 가입 요청 — primary-owner 만 결재한다. 7일 지난 대기는 만료로 본다 (docs/06. 사용자 관리.md §5)
        if (active == Role.PRIMARY_OWNER) {
            counts["signupRequests"] =
                jdbc
                    .sql("SELECT COUNT(*) FROM bo_signup_request WHERE status = 'PENDING' AND requested_at >= ${DbTime.minusDays(SignupController.EXPIRE_DAYS)}")
                    .query(Long::class.java)
                    .single()
        }
        val approver = active == Role.APPROVER || owner
        val charts = if (owner) ctx.loginCharts ?: loginCharts() else null
        return Dashboard(
            me,
            menuViews,
            common,
            if (owner) alerts.active() else emptyList(),
            counts,
            if (approver) approvals("approver = ? AND status = 'PENDING'", s.loginId, PENDING_LIMIT) else emptyList(),
            if (approver) approvals("approver = ? AND status <> 'PENDING' AND decided_at > ${DbTime.minusDays(RECENT_DAYS)}", s.loginId, PENDING_LIMIT) else emptyList(),
            if (active == Role.USER) approvals("requester = ?", s.loginId, PENDING_LIMIT) else emptyList(),
            Avatars.choices(role),
            charts?.stats.orEmpty(),
            charts?.week.orEmpty(),
            charts?.year.orEmpty(),
            layout.of(s.loginId),
        )
    }

    /**
     * 이번 달 · 이번 분기 · 올해의 접속 — 한국 날짜 기준 (docs/16. 화면.md §2-11). 연간 차트([loginYear]) 머리에 쓴다.
     * 원본은 감사 로그의 로그인 성공 기록. 누가(actor)는 접속 IP 라 ID 는 레코드에서 읽는다 (docs/09. 감사 로그/02. 레코드.md §1-2-1).
     */
    private fun loginStats(today: LocalDate): List<LoginStat> {
        val periods =
            listOf(
                "month" to today.withDayOfMonth(1),
                "quarter" to today.withMonth((today.monthValue - 1) / QUARTER_MONTHS * QUARTER_MONTHS + 1).withDayOfMonth(1),
                "year" to today.withDayOfYear(1),
            )
        val cols = periods.map { "COUNT(DISTINCT CASE WHEN t >= ? THEN id END), SUM(CASE WHEN t >= ? THEN 1 ELSE 0 END)" }
        val params = periods.flatMap { (_, from) -> listOf(startOf(from), startOf(from)) }
        return jdbc
            .sql("SELECT ${cols.joinToString(", ")} FROM ($LOGINS)")
            .params(params + listOf(startOf(periods.minOf { it.second }), startOf(today.plusDays(1))))
            .query { rs, _ -> periods.mapIndexed { i, (p, _) -> LoginStat(p, rs.getLong(i * 2 + 1), rs.getLong(i * 2 + 2)) } }
            .single()
    }

    /** 이번 주 월요일부터 오늘까지 하루씩 (docs/16. 화면.md §2-11) */
    private fun loginWeek(today: LocalDate): List<LoginPoint> {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val days = generateSequence(monday) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.map { it.toString() }.toList()
        return points("date(t, '+9 hours')", monday, today, days)
    }

    /** 올해 1월부터 이번 달까지 한 달씩 (docs/16. 화면.md §2-11) */
    private fun loginYear(today: LocalDate): List<LoginPoint> {
        val months = (1..today.monthValue).map { "%04d-%02d".format(today.year, it) }
        return points("strftime('%Y-%m', t, '+9 hours')", today.withDayOfYear(1), today, months)
    }

    /** [from] ~ [today] 의 로그인을 [bucket] 식(한국 날짜로 바꾼 칸)으로 묶어 [keys] 순서대로 칸 값 · 누적을 만든다 */
    private fun points(
        bucket: String,
        from: LocalDate,
        today: LocalDate,
        keys: List<String>,
    ): List<LoginPoint> {
        // 칸 · ID 마다 로그인 횟수
        val rows =
            jdbc
                .sql("SELECT $bucket AS k, id, COUNT(*) FROM ($LOGINS) GROUP BY k, id")
                .params(startOf(from), startOf(today.plusDays(1)))
                .query { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getLong(3)) }
                .list()
                .groupBy { it.first }
        val seen = mutableSetOf<String?>()
        var total = 0L
        return keys.map { key ->
            val list = rows[key].orEmpty()
            val logins = list.sumOf { it.third }
            seen += list.map { it.second }
            total += logins
            LoginPoint(key, list.size.toLong(), logins, seen.size.toLong(), total)
        }
    }

    private fun startOf(d: LocalDate) = DbTime.format(d.atStartOfDay(SEOUL).toInstant())

    private fun approvals(
        where: String,
        who: String,
        limit: Int,
    ): List<Approval> =
        jdbc
            .sql(
                "SELECT id, kind, target, requester, requester_employee_no, " +
                    "CASE WHEN status = 'APPROVED' AND expires_at <= ${DbTime.NOW} THEN 'EXPIRED' ELSE status END, requested_at, decided_at, expires_at, " +
                    "status = 'PENDING' AND requested_at < ${DbTime.plusSeconds(-LONG_WAIT_HOURS * 3600)} " +
                    "FROM bo_access_request WHERE $where ORDER BY id DESC LIMIT ?",
            ).params(who, limit)
            .query { rs, _ ->
                Approval(
                    rs.getLong(1).toString(),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getString(8),
                    rs.getString(9),
                    rs.getInt(10) == 1,
                )
            }.list()

    companion object {
        private const val PATH = "/api/dashboard"

        /** 오래 기다린 요청 24시간 · 최근 처리 내역 30일 (docs/16. 화면.md §2-6) */
        const val LONG_WAIT_HOURS = 24L
        const val RECENT_DAYS = 30L
        private const val PENDING_LIMIT = 50
        private const val QUARTER_MONTHS = 3
        private val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")

        /** 기간 [?, ?) 의 로그인 성공 — t 는 시각, id 는 로그인한 ID (소문자) */
        private const val LOGINS =
            "SELECT occurred_at AS t, lower(COALESCE(json_extract(record, '$.account.loginId'), json_extract(record, '$.request.loginId'))) AS id " +
                "FROM bo_audit_chain WHERE action = 'LOGIN' AND result = 'SUCCESS' AND occurred_at >= ? AND occurred_at < ?"
    }
}
