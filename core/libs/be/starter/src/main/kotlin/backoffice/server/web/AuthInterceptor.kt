package backoffice.server.web

import backoffice.crypto.Digests
import backoffice.crypto.Randoms
import backoffice.server.account.Accounts
import backoffice.server.auth.AuthController
import backoffice.server.auth.MinRole
import backoffice.server.auth.Role
import backoffice.server.db.DbTime
import backoffice.server.pii.AccessRequests
import backoffice.server.pii.PiiScreen
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor

/**
 * 처리기 앞의 권한 판정 — 권한은 BE 가 한다 (docs/14. 빌더 구조.md §6-9).
 * 1. 세션 — 끊겼으면 종료 사유를 돌려준다 (docs/03. 로그인.md §6-20 · §6-29)
 * 2. 비밀번호를 바꿔야 하는 상태면 비밀번호 변경만 (§2-5 · docs/04. 비밀번호.md §3-3)
 * 3. 등급 — 줄 때의 사번 · 부서 코드가 지금과 같을 때만 살아 있다 (docs/05. 계정 그룹.md §3-15). `minRole` 판정 (§6-1)
 * 4. `approval` 기능 — 사용자는 결재로 받은 권한이 있어야 (§6-6)
 * 5. `@PiiScreen` 에 원문 보기 1회 권한이 오면 확인 · 삭제한다 (docs/07. 개인정보 처리.md §4-7 · §4-8)
 */
class AuthInterceptor(
    private val accounts: Accounts,
    private val access: AccessRequests,
    private val jdbc: JdbcClient,
    private val blocks: backoffice.server.notice.Blocks,
    private val policy: backoffice.server.account.AccountPolicy,
) : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (handler !is HandlerMethod) return true
        val ctx = RequestContext.current(request) ?: return true
        val api =
            AnnotatedElementUtils.findMergedAnnotation(handler.method, BackofficeApi::class.java)
                ?: throw ApiException.denied().also { ctx.abnormal = "NO_API" }
        ctx.api = api
        ctx.action = api.action.ifEmpty { ctx.path }
        if (serviceApi(api, ctx) || api.public) return true

        val s = session(ctx)
        ctx.actor = s.loginId
        val role = roleOf(api, ctx, s)
        ctx.role = role
        val granted = permit(api, ctx, s, role)

        val screen = AnnotatedElementUtils.findMergedAnnotation(handler.method, PiiScreen::class.java)
        val token = request.getHeader(REVEAL_HEADER)
        if (screen != null && token != null) {
            if (!MinRole.USER.allows(granted)) throw ApiException.denied()
            val raw = Randoms.decodeToken(token) ?: throw revealExpired()
            val used =
                jdbc
                    .sql(
                        "DELETE FROM bo_pii_reveal WHERE token = ? AND session_hash = ? AND api = ? AND query_hash = ? AND expires_at > ${DbTime.NOW}",
                    ).params(Digests.sha384(raw), s.idHash, ctx.path, Digests.sha384(ctx.rawBody))
                    .update()
            if (used != 1) throw revealExpired()
            ctx.reveal = true
            ctx.action = "PII_VIEW"
        }
        return true
    }

    /**
     * 처리기 앞에서 이 요청이 통과할지 미리 본다 — 바꾸는 것이 없다 (ctx · DB 그대로). 첨부 검사를 트랜잭션 밖에서 먼저 돌릴지 정한다 (docs/21. 파일 저장.md §5-13).
     * 판정은 [preHandle] 과 같은 함수를 같은 순서로 쓴다. 오류 · 원문 보기 1회 권한(DB 를 지운다)이 실린 요청은 false
     */
    fun admits(
        entry: ApiCatalog.Entry,
        ctx: RequestContext,
        request: HttpServletRequest,
    ): Boolean {
        val api = entry.api
        if (api.service || api.public || (entry.screen != null && request.getHeader(REVEAL_HEADER) != null)) return false
        return try {
            val s = session(ctx)
            permit(api, null, s, roleOf(api, ctx, s))
            true
        } catch (_: ApiException) {
            false
        }
    }

    private fun session(ctx: RequestContext): backoffice.server.auth.SessionInfo =
        when (val st = ctx.session) {
            is RequestContext.SessionState.Valid -> {
                st.session
            }

            is RequestContext.SessionState.Ended -> {
                val e = AuthController.ended(st)
                throw ApiException(401, "SESSION_ENDED", e.message, "DENIED", mapOf("reason" to e.reason, "at" to e.at, "ip" to e.ip))
            }

            RequestContext.SessionState.None -> {
                throw ApiException(401, "LOGIN_REQUIRED", "로그인하세요.", "DENIED")
            }
        }

    /** BO 차단 · 계정 상태 · 비밀번호 변경 필요를 보고 등급을 낸다. 등급이 죽었으면 null */
    private fun roleOf(
        api: BackofficeApi,
        ctx: RequestContext,
        s: backoffice.server.auth.SessionInfo,
    ): Role? {
        // BO 차단 — owner 미만은 다음 요청부터 막는다. 세션은 두어 풀면 바로 이어 쓴다. 로그아웃은 된다.
        // 서비스 API 는 서비스 차단만 따른다 (docs/22. 공지사항.md §5)
        if (!backoffice.server.notice.Blocks
                .isServiceApi(ctx.path)
        ) {
            checkBoBlock(s, ctx)
        }
        if (s.isAd) return Role.USER
        val a = accounts.find(s.loginId) ?: throw ApiException(401, "SESSION_ENDED", "계정이 삭제되어 종료되었습니다.", "DENIED", mapOf("reason" to "DELETED"))
        if (a.lockedReason != null) throw ApiException(401, "SESSION_ENDED", "계정이 잠겨 종료되었습니다.", "DENIED", mapOf("reason" to "LOCKED"))
        if (!api.passwordChange && policy.mustChangePassword(a)) {
            throw ApiException(403, "PASSWORD_CHANGE_REQUIRED", "비밀번호를 바꾼 뒤 쓸 수 있습니다.", "DENIED")
        }
        return a.role.takeIf { a.roleValid }
    }

    /** 등급 · 결재 권한 판정. [ctx] 가 있으면 등급 밖 호출을 이상 요청으로 표시한다 */
    private fun permit(
        api: BackofficeApi,
        ctx: RequestContext?,
        s: backoffice.server.auth.SessionInfo,
        role: Role?,
    ): Role {
        if (role == null) throw ApiException.denied()
        // 화면은 등급 밖 메뉴를 보여 주지 않는다 — 등급 밖 API 를 부르면 화면 밖에서 만든 요청이다 (docs/01. 접근 통제.md §2-3-3)
        if (api.minRole.isNotEmpty() && api.minRole.none { it.allows(role) }) throw ApiException.denied().also { ctx?.abnormal = "ROLE" }
        if (api.minRole.isEmpty()) throw ApiException.denied()

        if (api.approval.isNotEmpty() && role == Role.USER && !access.hasValid(AccessRequests.Kind.FEATURE, api.approval, s)) {
            throw ApiException(403, "APPROVAL_REQUIRED", "결재로 권한을 받은 뒤 쓸 수 있습니다.", "DENIED", mapOf("target" to api.approval))
        }
        return role
    }

    /**
     * 서비스 서버 간 API 인가 — 서명은 ApiFilter 가 확인했다. 서명 없이 온 요청 · 서명으로 BO API 를 부른 요청은 한 번 더 막는다.
     * 서명을 확인한 서비스 API 면 true (세션 · 역할 판정을 건너뛴다)
     */
    private fun serviceApi(
        api: BackofficeApi,
        ctx: RequestContext,
    ): Boolean {
        if (api.service != ctx.serviceCaller) throw ApiException.denied()
        return api.service
    }

    private fun checkBoBlock(
        s: backoffice.server.auth.SessionInfo,
        ctx: RequestContext,
    ) {
        val b = blocks.bo() ?: return
        val manager = !s.isAd && accounts.find(s.loginId)?.let { MinRole.OWNER.allows(it.role) && it.roleValid && it.lockedReason == null } == true
        if (!manager && ctx.path != LOGOUT_PATH) throw blocks.boBlockedError(b)
    }

    companion object {
        /** 원문 보기 1회 권한을 싣는 헤더 */
        const val REVEAL_HEADER = "Pii-Reveal"
        private const val LOGOUT_PATH = "/api/auth/logout"

        fun revealExpired() = ApiException(403, "PII_REVEAL_EXPIRED", "다시 보려면 비밀번호를 입력하세요.", "DENIED")
    }
}
