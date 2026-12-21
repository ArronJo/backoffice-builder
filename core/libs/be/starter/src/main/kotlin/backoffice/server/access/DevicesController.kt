package backoffice.server.access

import backoffice.server.account.DeviceInfo
import backoffice.server.auth.MinRole
import backoffice.server.db.DbTime
import backoffice.server.db.args
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.IpRules
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 디바이스 관리 — 내가 로그인한 기기 · 브라우저 · OS · IP · 위치, 그리고 IP 차단 요청 (docs/01. 접근 통제.md §2-9).
 * 차단 요청은 바로 막고(bo_ip_block, reason USER_REQUEST), owner 이상이 확인해 승인 · 반려한다. 반려하면 차단을 푼다.
 * 요청 값은 IP 와 사유뿐이다 — IP 가 정말 내 로그인 기록에 있는지는 서버가 감사 로그에서 다시 찾는다 (docs/02. API 규칙.md §1-4).
 */
@RestController
class DevicesController(
    private val jdbc: JdbcClient,
    private val blocks: IpBlockList,
    private val device: DeviceInfo,
    private val history: LoginHistory,
    private val guard: IpBlockGuard,
    private val allow: IpAllowList,
) {
    data class Device(
        val ip: String,
        val device: String?,
        val browser: String?,
        val os: String?,
        val country: String?,
        val region: String?,
        val city: String?,
        val lastAt: String,
        val logins: Long,
        /** 지금 이 요청과 같은 IP · 브라우저 · OS */
        val current: Boolean,
        /** 차단 상태 — null(막히지 않음) · BLOCKED(관리자 · 자동 차단) · PENDING(내 요청, 확인 대기) · APPROVED(내 요청, 확인됨) */
        val block: String?,
    )

    data class ListResult(
        val days: Int,
        val myIp: String,
        val devices: List<Device>,
    )

    data class BlockRequest(
        val ip: String = "",
        val reason: String = "",
    )

    data class Done(
        val message: String,
    )

    data class Review(
        val id: String,
        val ip: String,
        val requester: String,
        val reason: String,
        val requestedAt: String,
        val status: String,
        val reviewer: String?,
        val reviewedAt: String?,
        val country: String?,
        val region: String?,
        val city: String?,
        /** 지금도 bo_ip_block 에 남아 있는가 — 차단 IP 관리에서 먼저 풀었으면 false */
        val stillBlocked: Boolean,
    )

    data class IdRequest(
        val id: String = "",
    )

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/api/me/devices")
    fun devices(req: HttpServletRequest): ListResult {
        val ctx = RequestContext.of(req)
        val me = ctx.sessionInfo!!.loginId
        val mine = myRequests(me)
        val devices =
            history
                .recent(me)
                .groupBy { Triple(it.ip, it.browser, it.os) }
                .map { (k, list) ->
                    val last = list.maxBy { it.at }
                    val place = device.place(k.first)
                    val blocked = blocks.blockedBy(k.first)
                    Device(
                        k.first,
                        last.device,
                        k.second,
                        k.third,
                        place?.country,
                        place?.region,
                        place?.city,
                        last.at,
                        list.size.toLong(),
                        k.first == ctx.clientIp && k.second == ctx.browser && k.third == ctx.os,
                        when {
                            blocked == null -> null
                            blocked.reason == USER_REQUEST && mine[k.first] != null -> mine[k.first]
                            else -> "BLOCKED"
                        },
                    )
                }.sortedByDescending { it.lastAt }
        return ListResult(DAYS.toInt(), ctx.clientIp, devices)
    }

    @BackofficeApi(minRole = [MinRole.ANY], action = ACTION_REQUEST)
    @PostMapping("/api/me/devices/block")
    fun block(
        @RequestBody body: BlockRequest,
        req: HttpServletRequest,
    ): Done {
        val ctx = RequestContext.of(req)
        val me = ctx.sessionInfo!!.loginId
        val reason = body.reason.trim()
        if (!backoffice.server.web.Visible
                .has(reason) || reason.codePointCount(0, reason.length) > IpBlockController.MAX_MEMO
        ) {
            throw ApiException.invalid("사유는 1 ~ ${IpBlockController.MAX_MEMO}자로 입력하세요.")
        }
        val rule =
            try {
                IpRules.screen(body.ip)
            } catch (e: IpRules.Invalid) {
                throw ApiException.invalid(e.message ?: "IP 주소 형식이 아닙니다.").apply { initCause(e) }
            }
        // 내 로그인 기록에 있는 IP 하나만 — 범위 · 남의 IP 는 받지 않는다
        if (history.recent(me).none { it.ip == rule.entry }) throw ApiException.invalid("최근 ${DAYS}일 안에 이 계정으로 로그인한 IP 만 차단을 요청할 수 있습니다.")
        // 스스로 막히지 않게 — 지금 접속한 IP 는 받지 않는다 (§2-4 와 같다)
        if (rule.matches(ctx.clientIp)) throw ApiException.invalid("지금 접속하신 IP 는 차단을 요청할 수 없습니다.")
        // 여럿이 함께 쓰는 IP 는 받지 않는다 — 바로 막으면 그 IP 뒤의 모든 사용자가, 확인할 owner 까지 막힌다 (§2-8 의 (1))
        if (shared(rule, me)) throw ApiException.invalid("여러 사용자가 함께 쓰는 IP 는 차단을 요청할 수 없습니다. 관리자에게 문의하세요.")
        if (blocks.isBlocked(rule.entry)) throw ApiException.invalid("이미 차단된 IP 입니다.")
        ctx.requestBody = linkedMapOf("ip" to rule.entry, "reason" to reason)
        jdbc
            .sql("INSERT INTO bo_ip_block (entry, reason, detail, created_by, created_at) VALUES (?, ?, ?, ?, ${DbTime.NOW})")
            .args(rule.entry, USER_REQUEST, reason, me)
            .update()
        jdbc
            .sql("INSERT INTO bo_ip_block_request (ip, requester, reason, requested_at, status) VALUES (?, ?, ?, ${DbTime.NOW}, 'PENDING')")
            .args(rule.entry, me, reason)
            .update()
        blocks.refreshAfterCommit()
        return Done("차단했습니다. owner 이상이 확인하면 차단이 확정되고, 반려되면 다시 열립니다.")
    }

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/ip-block/requests")
    fun requests(): List<Review> {
        val live =
            blocks
                .load()
                .filter { it.reason == USER_REQUEST }
                .map { it.rule.entry }
                .toSet()
        return jdbc
            .sql(
                "SELECT id, ip, requester, reason, requested_at, status, reviewer, reviewed_at FROM bo_ip_block_request " +
                    "WHERE status = 'PENDING' OR reviewed_at > ${DbTime.minusDays(RECENT_DAYS)} ORDER BY status = 'PENDING' DESC, id DESC LIMIT ?",
            ).args(LIMIT)
            .query { rs, _ ->
                val ip = rs.getString(2)
                val place = device.place(ip)
                Review(
                    rs.getLong(1).toString(),
                    ip,
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getString(8),
                    place?.country,
                    place?.region,
                    place?.city,
                    ip in live,
                )
            }.list()
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION_APPROVE)
    @PostMapping("/api/ip-block/requests/approve")
    fun approve(
        @RequestBody body: IdRequest,
        req: HttpServletRequest,
    ): Done {
        val (ctx, row) = pending(body, req)
        if (blocks.load().none { it.rule.entry == row.ip && it.reason == USER_REQUEST }) {
            throw ApiException.invalid("이미 풀린 차단입니다. 반려로 닫으세요.")
        }
        decide(row.id, "APPROVED", ctx.actor)
        return Done("승인했습니다. 차단이 그대로 유지됩니다.")
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = ACTION_REJECT)
    @PostMapping("/api/ip-block/requests/reject")
    fun reject(
        @RequestBody body: IdRequest,
        req: HttpServletRequest,
    ): Done {
        val (ctx, row) = pending(body, req)
        // 이 요청이 만든 차단만 푼다 — 관리자 · 자동 차단으로 바뀌었으면 손대지 않는다
        jdbc.sql("DELETE FROM bo_ip_block WHERE entry = ? AND reason = ?").args(row.ip, USER_REQUEST).update()
        decide(row.id, "REJECTED", ctx.actor)
        blocks.refreshAfterCommit()
        return Done("반려했습니다. 차단을 풀었습니다. 다른 서버에는 10초 안에 반영됩니다.")
    }

    private data class Pending(
        val id: Long,
        val ip: String,
        val requester: String,
    )

    /** 확인 대기 요청 하나. 자기 요청은 자기가 확인하지 않는다 */
    private fun pending(
        body: IdRequest,
        req: HttpServletRequest,
    ): Pair<RequestContext, Pending> {
        val ctx = RequestContext.of(req)
        val id = body.id.toLongOrNull() ?: throw ApiException.invalid("요청 번호가 올바르지 않습니다.")
        val row =
            jdbc
                .sql("SELECT id, ip, requester FROM bo_ip_block_request WHERE id = ? AND status = 'PENDING'")
                .args(id)
                .query { rs, _ -> Pending(rs.getLong(1), rs.getString(2), rs.getString(3)) }
                .optional()
                .orElseThrow { ApiException.notFound("확인 대기 중인 요청이 아닙니다.") }
        if (row.requester == ctx.sessionInfo!!.loginId) throw ApiException.denied("본인이 한 요청은 다른 owner 가 확인해야 합니다.")
        ctx.requestBody = linkedMapOf("id" to row.id.toString(), "ip" to row.ip, "requester" to row.requester)
        return ctx to row
    }

    private fun decide(
        id: Long,
        status: String,
        reviewer: String,
    ) {
        jdbc
            .sql("UPDATE bo_ip_block_request SET status = ?, reviewer = ?, reviewed_at = ${DbTime.NOW} WHERE id = ? AND status = 'PENDING'")
            .args(status, reviewer, id)
            .update()
    }

    /**
     * 여럿이 함께 쓰는 IP 인가 — 셋 중 하나면 그렇다. 거절 문구는 하나다(어느 쪽인지 드러내지 않는다).
     * 1. 화면 서버 · 신뢰 프록시 주소 — 자동 차단과 같은 판정([IpBlockGuard.frontServer]). 주소 하나면 [IpRules.Rule.range] 가 표준 꼴(`0::1` → `0:0:0:0:0:0:0:1`)이라 둘 다 본다
     * 2. 기본 허용 목록(설정 파일)에 그대로 적힌 주소 하나
     * 3. 최근 [DAYS]일 안에 다른 계정도 로그인한 주소 (NAT · VDI 출구)
     */
    private fun shared(
        rule: IpRules.Rule,
        me: String,
    ): Boolean {
        if (guard.frontServer(rule.entry) || guard.frontServer(rule.range)) return true
        if (allow.base.any { it.range == rule.range }) return true
        val self = me.trim().lowercase()
        return history.accountsFrom(rule).any { it != self }
    }

    /** 내 요청이 만든 차단의 상태 — IP → PENDING · APPROVED (가장 최근 요청) */
    private fun myRequests(me: String): Map<String, String> =
        jdbc
            .sql("SELECT ip, status FROM bo_ip_block_request WHERE requester = ? AND status <> 'REJECTED' ORDER BY id")
            .args(me)
            .query { rs, _ -> rs.getString(1) to rs.getString(2) }
            .list()
            .toMap()

    companion object {
        const val USER_REQUEST = "USER_REQUEST"
        const val ACTION_REQUEST = "IP_BLOCK_REQUEST"
        const val ACTION_APPROVE = "IP_BLOCK_APPROVE"
        const val ACTION_REJECT = "IP_BLOCK_REJECT"

        /** 보여 주는 로그인 기록 기간 */
        const val DAYS = LoginHistory.DAYS
        private const val RECENT_DAYS = 30L
        private const val LIMIT = 200
    }
}
