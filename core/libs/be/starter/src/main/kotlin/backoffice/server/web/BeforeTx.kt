package backoffice.server.web

import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/**
 * DB 트랜잭션을 열기 **전에** 끝내 둘 느린 일 (docs/04. 비밀번호.md §4-6-1).
 * 트랜잭션은 시작부터 SQLite 의 하나뿐인 쓰기 잠금(BEGIN IMMEDIATE)을 쥔다 — 그 안에서 비밀번호 해시나 체인 검증을 하면
 * 로그인하지 않은 사람의 요청 몇 개로도 다른 모든 요청이 밀린다 (보안 점검, 2026-12-22).
 */
interface BeforeTx {
    /** [admitted] 는 로그인 · 등급 · 결재 판정을 지나는 요청인가(공개 API 는 false). [ApiException] 을 던지면 그대로 거절한다 */
    fun before(
        ctx: RequestContext,
        admitted: Boolean,
    )
}

@Component
class Preparations(
    private val catalog: ApiCatalog,
    private val auth: ObjectProvider<AuthInterceptor>,
    private val steps: ObjectProvider<BeforeTx>,
) {
    private val log = LoggerFactory.getLogger(Preparations::class.java)

    /** @return 거절할 이유 — 없으면 null */
    @Suppress("TooGenericExceptionCaught")
    fun run(
        ctx: RequestContext,
        request: HttpServletRequest,
    ): ApiException? {
        val entry = catalog.find(ctx.path) ?: return null
        return try {
            val admitted = auth.getObject().admits(entry, ctx, request)
            if (admitted || entry.api.public) steps.forEach { it.before(ctx, admitted) }
            null
        } catch (e: ApiException) {
            e
        } catch (e: Exception) {
            // 미리 하지 못했을 뿐이다 — 처리기가 정상 순서로 다시 판정한다
            log.error("트랜잭션 전 준비 실패 — API={}", ctx.action, e)
            null
        }
    }
}
