package backoffice.server.web

import backoffice.server.access.IpBlockList
import backoffice.server.audit.Aggregates
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 화면 IP 확인 — 화면 서버(Next)의 proxy 가 화면 · 정적 파일을 내주기 전에 부른다 (docs/01. 접근 통제.md §1-8).
 * 판정은 API 와 같다 — [ClientIp.resolve] 로 접속 IP 를 정하고 [ClientIp.allowed] 로 본다. 허용 204, 거절 403.
 * API 가 아니라 감사 로그에 성공을 남기지 않는다(화면을 열 때마다 줄이 쌓인다). 거절은 API 와 같은 IP_DENIED 묶음 기록으로 남는다.
 * 응답에 목록 · 판정 근거를 싣지 않는다 — 부른 쪽은 허용인지 아닌지만 안다.
 * 단 차단 IP(docs/01. 접근 통제.md §2-5)는 본문에 `{"code":"BLOCKED","ip":…,"blockedAt":…}` 를 실어 화면이 접속 IP · 차단 시각과
 * "관리자에게 문의" 안내를 띄우게 한다. 사유 · 판정 근거는 싣지 않는다 — 관리자가 차단 IP 관리 화면에서 IP 로 찾는다.
 */
class IpGateFilter(
    private val clientIp: ClientIp,
    private val aggregates: Aggregates,
    private val blocks: IpBlockList,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val ip = clientIp.resolve(request)
        response.setHeader("Cache-Control", "no-store")
        val blocked = if (clientIp.allowed(ip)) blocks.blockedBy(ip) else null
        if (blocked != null) {
            aggregates.ipBlocked(ip, request.method)
            response.status = HttpServletResponse.SC_FORBIDDEN
            response.contentType = "application/json;charset=UTF-8"
            response.writer.write(mapper.writeValueAsString(linkedMapOf("code" to BLOCKED, "ip" to ip, "blockedAt" to blocked.createdAt)))
            return
        }
        if (clientIp.allowed(ip)) {
            response.status = HttpServletResponse.SC_NO_CONTENT
            return
        }
        aggregates.ipDenied(ip, request.method)
        response.status = HttpServletResponse.SC_FORBIDDEN
    }

    companion object {
        /** 화면 서버가 부르는 주소 — `/api/` 밖이라 API 규칙 · 감사 필터를 지나지 않는다 */
        const val PATH = "/ip-check"

        /** 차단 IP 응답 본문 — 화면 서버가 차단 안내를 고른다 */
        const val BLOCKED = "BLOCKED"
        private val mapper =
            tools.jackson.databind.json.JsonMapper
                .builder()
                .build()
    }
}
