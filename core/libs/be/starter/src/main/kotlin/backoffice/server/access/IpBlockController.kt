package backoffice.server.access

import backoffice.server.auth.MinRole
import backoffice.server.auth.Role
import backoffice.server.db.DbTime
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
 * 차단 IP 관리 메뉴 — owner 는 보기만, primary-owner 만 차단하고 푼다 (docs/01. 접근 통제.md §2-4).
 * 자동 차단은 [IpBlockGuard] 가 넣는다. 감사 로그는 `IP_BLOCK` · `IP_UNBLOCK` (docs/09. 감사 로그/02. 레코드.md §2-28 · §2-29).
 */
@RestController
class IpBlockController(
    private val blocks: IpBlockList,
    private val jdbc: JdbcClient,
) {
    data class Row(
        val entry: String,
        val range: String,
        val reason: String,
        val detail: String,
        val createdBy: String,
        val createdAt: String,
    )

    data class ListResult(
        val rows: List<Row>,
        val myIp: String,
        val canEdit: Boolean,
    )

    data class AddRequest(
        val entry: String = "",
        val memo: String = "",
    )

    data class DeleteRequest(
        val entry: String = "",
    )

    data class Done(
        val message: String,
    )

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/ip-block/list")
    fun list(req: HttpServletRequest): ListResult {
        val ctx = RequestContext.of(req)
        return ListResult(
            rows = blocks.load().map { Row(it.rule.entry, it.rule.range, it.reason, it.detail, it.createdBy, it.createdAt) },
            myIp = ctx.clientIp,
            canEdit = ctx.role == Role.PRIMARY_OWNER,
        )
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = IpBlockGuard.ACTION_BLOCK)
    @PostMapping("/api/ip-block/add")
    fun add(
        @RequestBody body: AddRequest,
        req: HttpServletRequest,
    ): Done {
        val ctx = RequestContext.of(req)
        val rule =
            try {
                IpRules.screen(body.entry)
            } catch (e: IpRules.Invalid) {
                throw ApiException.invalid(e.message ?: "IP 주소 형식이 아닙니다.").apply { initCause(e) }
            }
        val memo = body.memo.trim()
        if (!backoffice.server.web.Visible
                .has(memo) || memo.codePointCount(0, memo.length) > MAX_MEMO
        ) {
            throw ApiException.invalid("사유는 1 ~ ${MAX_MEMO}자로 입력하세요.")
        }
        // 스스로 막히지 않게 — 지금 접속한 IP 를 덮는 항목은 받지 않는다 (§2-4)
        if (rule.matches(ctx.clientIp)) throw ApiException.invalid("지금 접속하신 IP 가 포함되어 차단하지 않았습니다.")
        ctx.requestBody = linkedMapOf("entry" to rule.entry, "reason" to IpBlockGuard.ADMIN, "detail" to memo)
        val inserted =
            jdbc
                .sql("INSERT INTO bo_ip_block (entry, reason, detail, created_by, created_at) VALUES (?, ?, ?, ?, ${DbTime.NOW}) ON CONFLICT(entry) DO NOTHING")
                .params(rule.entry, IpBlockGuard.ADMIN, memo, ctx.actor)
                .update()
        if (inserted == 0) throw ApiException.invalid("이미 차단된 IP · 범위입니다.")
        blocks.refreshAfterCommit()
        return Done("차단했습니다. 다른 서버에는 10초 안에 반영됩니다.")
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = IpBlockGuard.ACTION_UNBLOCK)
    @PostMapping("/api/ip-block/delete")
    fun delete(
        @RequestBody body: DeleteRequest,
        req: HttpServletRequest,
    ): Done {
        val ctx = RequestContext.of(req)
        val entry = body.entry.trim()
        val row = blocks.load().firstOrNull { it.rule.entry == entry } ?: throw ApiException.notFound("차단되어 있지 않은 IP · 범위입니다.")
        ctx.requestBody = linkedMapOf("entry" to entry, "prevReason" to row.reason, "prevDetail" to row.detail)
        jdbc.sql("DELETE FROM bo_ip_block WHERE entry = ?").param(entry).update()
        blocks.refreshAfterCommit()
        return Done("차단을 풀었습니다. 다른 서버에는 10초 안에 반영됩니다.")
    }

    companion object {
        const val MAX_MEMO = 50
    }
}
