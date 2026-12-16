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
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 접근 IP 관리 메뉴 — owner 는 보기만, primary-owner 만 더하고 지운다 (docs/01. 접근 통제.md §1-5).
 * 설정 파일의 기본 목록은 보여 주기만 한다. 화면에서는 `bo_ip_allow` 의 추가 목록만 바꾼다.
 * 감사 로그는 공통 필터가 요청 본문(entry · memo)과 함께 남긴다.
 */
@RestController
class IpAllowController(
    private val allowList: IpAllowList,
    private val jdbc: JdbcClient,
) {
    data class BaseRow(
        val entry: String,
        val range: String,
    )

    data class AddedRow(
        val entry: String,
        val range: String,
        val memo: String,
        val createdBy: String,
        val createdAt: String,
    )

    data class ListResult(
        val base: List<BaseRow>,
        val added: List<AddedRow>,
        val myIp: String,
        val myIpAllowedBy: String?,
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
    @PostMapping("/api/ip-allow/list")
    fun list(req: HttpServletRequest): ListResult {
        val ctx = RequestContext.of(req)
        val added = allowList.load()
        return ListResult(
            base = allowList.base.map { BaseRow(it.entry, it.range) },
            added = added.map { AddedRow(it.rule.entry, it.rule.range, it.memo, it.createdBy, it.createdAt) },
            myIp = ctx.clientIp,
            myIpAllowedBy = allowList.allowedBy(ctx.clientIp, added),
            canEdit = ctx.role == Role.PRIMARY_OWNER,
        )
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = "IP_ALLOW_ADD")
    @PostMapping("/api/ip-allow/add")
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
            throw ApiException.invalid("설명은 1 ~ ${MAX_MEMO}자로 입력하세요.")
        }
        if (allowList.base.any { it.entry == rule.entry }) throw ApiException.invalid("이미 기본 허용 IP 에 있는 항목입니다.")
        val count = jdbc.sql("SELECT COUNT(*) FROM bo_ip_allow").query(Long::class.java).single()
        if (count >= MAX_ENTRIES) throw ApiException.invalid("추가 허용 IP 는 ${MAX_ENTRIES}개까지 등록할 수 있습니다.")
        // 같은 항목이 있으면 넣지 않는다 — 이 DB 는 기본키 위반을 DataIntegrityViolationException 으로 바꾸지 않아 건수로 본다
        val inserted =
            jdbc
                .sql("INSERT INTO bo_ip_allow (entry, memo, created_by, created_at) VALUES (?, ?, ?, ${DbTime.NOW}) ON CONFLICT(entry) DO NOTHING")
                .params(rule.entry, memo, ctx.actor)
                .update()
        if (inserted == 0) throw ApiException.invalid("이미 등록된 IP · 범위입니다.")
        refreshAfterCommit()
        return Done("추가했습니다. 다른 서버에는 10초 안에 반영됩니다.")
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = "IP_ALLOW_DELETE")
    @PostMapping("/api/ip-allow/delete")
    fun delete(
        @RequestBody body: DeleteRequest,
        req: HttpServletRequest,
    ): Done {
        val ctx = RequestContext.of(req)
        val entry = body.entry.trim()
        val added = allowList.load()
        if (added.none { it.rule.entry == entry }) throw ApiException.notFound("등록되어 있지 않은 IP · 범위입니다.")
        // 지운 뒤에도 지금 접속한 IP 가 허용되어야 한다 — 스스로 막히지 않게
        if (allowList.allowedBy(ctx.clientIp, added.filterNot { it.rule.entry == entry }) == null) {
            throw ApiException.invalid("이 항목을 삭제하시면 지금 접속하신 IP 가 더 이상 허용되지 않아 삭제하지 않았습니다. 다른 허용된 위치에서 접속해 삭제하세요.")
        }
        jdbc.sql("DELETE FROM bo_ip_allow WHERE entry = ?").param(entry).update()
        refreshAfterCommit()
        return Done("삭제했습니다. 다른 서버에는 10초 안에 반영됩니다.")
    }

    /** 감사 기록과 함께 확정된 뒤에 사본을 다시 읽는다 — 되돌려진 변경이 사본에 남지 않게 */
    private fun refreshAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            allowList.refresh()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = allowList.refresh()
            },
        )
    }

    companion object {
        const val MAX_MEMO = 50
        const val MAX_ENTRIES = 200
    }
}
