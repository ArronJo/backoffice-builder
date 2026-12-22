package backoffice.server.attachment

import backoffice.server.auth.Envelopes
import backoffice.server.auth.MinRole
import backoffice.server.auth.PasswordConfirm
import backoffice.server.auth.Role
import backoffice.server.business.Business
import backoffice.server.pii.PiiScreen
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Menu
import backoffice.server.web.MenuCatalog
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 설정 > 업로드 파일 관리 — 모든 메뉴의 첨부 파일. owner 이상 (docs/21. 파일 저장.md §11, 사용자 결정 2026-11-30).
 * 메뉴 자신이 거절할 파일(권한 · 데이터 범위)은 여기서도 없는 것으로 답한다 (§11-1-1).
 * 파일 이름은 가린 값으로 보이고, 개인정보 보기(비밀번호 다시 확인 → 1회 권한)로만 원문이 보인다 — 노출 건수가 감사 로그에 남는다.
 * 내려받기는 사유, 지우기는 사유 · 본인 비밀번호를 받는다. 모두 감사 로그에 남는다.
 */
@RestController
class AttachmentAdminController(
    private val attachments: Attachments,
    private val menus: ObjectProvider<MenuCatalog>,
    private val envelopes: Envelopes,
    private val passwordConfirm: PasswordConfirm,
) {
    data class Search(
        val menu: String = "",
        val page: Int = 1,
        val size: Int = 25,
    )

    data class MenuName(
        val id: String,
        val name: String,
    )

    data class ListResult(
        val items: List<AttachmentAdminRow>,
        val page: Int,
        val size: Int,
        val total: Int,
        /** 첨부가 붙을 수 있는 메뉴 — 고르기 칸과 메뉴 이름 표시에 쓴다 */
        val menus: List<MenuName>,
    )

    data class Target(
        val id: String = "",
        val reason: String = "",
        val sealed: Sealed? = null,
    )

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PiiScreen(SCREEN)
    @PostMapping("/api/attachments/list")
    fun list(
        @RequestBody s: Search,
        req: HttpServletRequest,
    ): ListResult {
        Page.check(s.page, s.size)
        val menu = s.menu.trim()
        val (rows, total) = attachments.page(menu, s.page, s.size, limits(req, "detail"))
        return ListResult(rows, s.page.coerceAtLeast(1), s.size, total, menuNames())
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = "FILE_DOWNLOAD")
    @PostMapping("/api/attachments/download")
    fun download(
        @RequestBody t: Target,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val (menu, number) = attachments.locate(t.id, limits(req, "detail")) ?: throw ApiException.notFound()
        return attachments.download(menu, AttachmentDownload(number, t.id, t.reason), req)
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = "FILE_DELETE")
    @PostMapping("/api/attachments/delete")
    fun delete(
        @RequestBody t: Target,
        req: HttpServletRequest,
    ): Map<String, String> {
        val ctx = RequestContext.of(req)
        val reason = t.reason.trim()
        if (!backoffice.server.web.Visible
                .has(reason) || reason.codePointCount(0, reason.length) > MAX_REASON
        ) {
            throw ApiException.invalid("삭제 사유를 1 ~ ${MAX_REASON}자로 입력하세요.")
        }
        val (menu, number) = attachments.locate(t.id, limits(req, "update")) ?: throw ApiException.notFound()
        passwordConfirm.check(ctx, envelopes.open(t.sealed, "/api/attachments/delete")["password"].orEmpty())
        attachments.delete(menu, AttachmentRef(number, t.id), req)
        // 글 화면의 삭제와 구분되게 사유를 함께 남긴다 — 파일 이름은 남기지 않는다
        ctx.requestBody = linkedMapOf("menu" to menu, "number" to number, "id" to t.id, "reason" to reason)
        return mapOf("message" to "파일을 삭제했습니다.")
    }

    /** 메뉴의 첨부 API 와 같은 기준 — [feature] 권한이 없는 메뉴는 전체를 빼고, 본인 · 부서 범위 메뉴는 범위 안의 행만 남긴다 (docs/21. 파일 저장.md §11-1-1) */
    private fun limits(
        req: HttpServletRequest,
        feature: String,
    ): List<AttachmentLimit> {
        val role = RequestContext.of(req).role
        val known = allMenus()
        // 정의에서 지웠거나 id 를 바꾼 메뉴의 파일 — 권한 · 범위를 알 수 없으므로 primary-owner 만 다룬다
        val orphans =
            if (role == Role.PRIMARY_OWNER) emptyList() else (attachments.menus - known.map { it.id }.toSet() - NOTICE_MENU).map { AttachmentLimit(it) }
        return orphans +
            known.mapNotNull { m ->
                val scope = m.scope
                if (role == null || m.features[feature]?.minRole?.allows(role) != true) return@mapNotNull AttachmentLimit(m.id)
                if (scope == null) return@mapNotNull null
                // 세션에 사번 · 부서가 없으면 거절 예외다 — 화면 전체를 막지 않고 그 메뉴만 뺀다
                val value = runCatching { Business.scopeValue(req, scope.type) }.getOrNull()
                if (value == null) AttachmentLimit(m.id) else AttachmentLimit(m.id, scope, value)
            }
    }

    private fun allMenus(): List<Menu> = menus.orderedStream().flatMap { it.menus().stream() }.toList()

    private fun menuNames(): List<MenuName> = allMenus().sortedBy { it.order }.map { MenuName(it.id, it.name) }

    companion object {
        /** 개인정보 보기 대상 화면 이름 (docs/07. 개인정보 처리.md §4-11) */
        const val SCREEN = "attachments"
        private const val MAX_REASON = 200

        /** 메뉴 목록에 없는 BO 공지의 첨부 — owner 이상이 쓰는 화면이라 그대로 둔다 */
        private const val NOTICE_MENU = "bo-notice"
    }
}
