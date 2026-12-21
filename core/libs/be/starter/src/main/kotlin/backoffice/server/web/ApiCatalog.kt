package backoffice.server.web

import backoffice.server.pii.PiiScreen
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

/**
 * `/api/` 처리기 목록 — 경로 → `@BackofficeApi` · `@PiiScreen`. 경로에 값을 넣지 않아 경로가 곧 API 명이다 (docs/02. API 규칙.md §1-4).
 * [verify] 는 기동할 때 부른다 — `@BackofficeApi` 없는 처리기 · POST 가 아닌 처리기 · 경로 변수가 있으면 기동을 막는다.
 * 인증 예외(`public = true`)는 [PUBLIC_APIS] 와 정확히 같아야 한다 — 어긋나면 기동을 막는다 (docs/02. API 규칙.md §6-6).
 */
class ApiCatalog(
    private val mapping: RequestMappingHandlerMapping,
) {
    data class Entry(
        val path: String,
        val api: BackofficeApi,
        val screen: String?,
        val handler: HandlerMethod,
    ) {
        val action: String get() = api.action.ifEmpty { path }
    }

    private val entries: Map<String, Entry> by lazy {
        mapping.handlerMethods
            .flatMap { (info, hm) ->
                val api = AnnotatedElementUtils.findMergedAnnotation(hm.method, BackofficeApi::class.java)
                info.patternValues.filter { it.startsWith("/api/") }.mapNotNull { p ->
                    api?.let {
                        Entry(p, it, AnnotatedElementUtils.findMergedAnnotation(hm.method, PiiScreen::class.java)?.value, hm)
                    }
                }
            }.associateBy { it.path }
    }

    fun find(path: String): Entry? = entries[path]

    fun all(): Collection<Entry> = entries.values

    fun verify() {
        val problems = mutableListOf<String>()
        for ((info, hm) in mapping.handlerMethods) {
            val paths = info.patternValues.filter { it.startsWith("/api/") }
            if (paths.isEmpty()) continue
            if (AnnotatedElementUtils.findMergedAnnotation(hm.method, BackofficeApi::class.java) == null) problems += "@BackofficeApi 없음: $paths"
            if (info.methodsCondition.methods != setOf(RequestMethod.POST)) problems += "POST 가 아님: $paths"
            if (paths.any { '{' in it }) problems += "경로에 값을 넣음: $paths"
        }
        problems +=
            serviceProblems(
                mapping.handlerMethods.flatMap { (info, hm) ->
                    val api = AnnotatedElementUtils.findMergedAnnotation(hm.method, BackofficeApi::class.java)
                    info.patternValues.filter { it.startsWith("/api/") && api != null }.map { Handler(it, api!!, hm.beanType.name) }
                },
            )
        problems +=
            publicProblems(
                mapping.handlerMethods.flatMap { (info, hm) ->
                    val api = AnnotatedElementUtils.findMergedAnnotation(hm.method, BackofficeApi::class.java)
                    info.patternValues.filter { it.startsWith("/api/") && api != null }.map { Handler(it, api!!, hm.beanType.name) }
                },
            )
        check(problems.isEmpty()) { "API 규칙 위반 — ${problems.joinToString(" · ")}" }
    }

    /** 인증 예외 판정에 쓰는 처리기 한 줄 — 경로 · 어노테이션 · 처리기 클래스 이름 */
    data class Handler(
        val path: String,
        val api: BackofficeApi,
        val owner: String,
    )

    companion object {
        /**
         * 로그인 없이 부를 수 있는 API — **이 목록이 유일한 원본이다** (docs/02. API 규칙.md §6-5 · §6-6).
         * 설정 파일로 늘리거나 줄일 수 없다. 늘리려면 이 목록과 처리기를 함께 고쳐 공통 라이브러리를 다시 배포한다.
         */
        val PUBLIC_APIS: Set<String> =
            setOf(
                "/api/auth/nonce",
                "/api/auth/login",
                "/api/session/status",
                "/api/auth/registration/status",
                "/api/auth/registration",
                "/api/auth/registration/reset",
                "/api/health",
                // 로그인 화면의 가입 요청 — 계정이 없는 사람이 요청을 남긴다. 요청만 쌓이고 primary-owner 가 승인해야 계정이 생긴다 (사용자 결정, 2026-11-26)
                "/api/auth/signup",
                // 잠긴 계정의 잠금 해제 요청 — 로그인할 수 없는 사람이 비밀번호를 넣어 요청한다. 응답은 언제나 같고 owner 이상이 승인해야 풀린다 (사용자 결정, 2026-12-21)
                "/api/auth/unlock-request",
            )

        /**
         * BO 세션 대신 서비스 서버 서명으로 인증하는 API — **이 목록이 유일한 원본이다** ([backoffice.server.service.ServiceAuth]).
         * 개인정보 유출 공지의 게시 조회 · 본인 조회 (개인정보 보호법 제34조, 사용자 결정 2026-12-07)
         */
        val SERVICE_APIS: Set<String> =
            setOf(
                "/api/service/pii-breach/list",
                "/api/service/pii-breach/detail",
                "/api/service/pii-breach/lookup",
            )

        /** 서명 인증 API 가 [SERVICE_APIS] 와 어긋나는 곳 — 비어 있어야 기동한다 */
        fun serviceProblems(handlers: List<Handler>): List<String> {
            val problems = mutableListOf<String>()
            val signed = handlers.filter { it.api.service }
            for (h in signed) {
                if (h.path !in SERVICE_APIS) problems += "목록에 없는 서명 인증 API: ${h.path}"
                if (!h.path.startsWith("/api/service/")) problems += "서명 인증 API 는 /api/service/ 아래여야 함: ${h.path}"
                if (!h.owner.startsWith(PUBLIC_OWNER_PACKAGE)) problems += "공통 라이브러리 밖의 서명 인증 API: ${h.path} (${h.owner})"
                if (h.api.public || h.api.minRole.isNotEmpty() || h.api.approval.isNotEmpty()) problems += "서명 인증 API 에 인증 예외 · 역할 · 결재를 함께 적음: ${h.path}"
            }
            val signedPaths = signed.map { it.path }.toSet()
            for (p in SERVICE_APIS - signedPaths) {
                problems += if (handlers.any { it.path == p }) "목록에 있으나 서명 인증이 아님: $p" else "목록에 있으나 처리기가 없음: $p"
            }
            return problems
        }

        /** 인증 예외는 공통 라이브러리 처리기만 둘 수 있다 — 업무 코드는 `public = true` 를 쓸 수 없다 */
        const val PUBLIC_OWNER_PACKAGE = "backoffice.server."

        /** 인증 예외가 [PUBLIC_APIS] 와 어긋나는 곳 — 비어 있어야 기동한다 */
        fun publicProblems(handlers: List<Handler>): List<String> {
            val problems = mutableListOf<String>()
            val open = handlers.filter { it.api.public }
            for (h in open) {
                if (h.path !in PUBLIC_APIS) problems += "목록에 없는 인증 예외: ${h.path}"
                if (!h.owner.startsWith(PUBLIC_OWNER_PACKAGE)) problems += "공통 라이브러리 밖의 인증 예외: ${h.path} (${h.owner})"
                if (h.api.minRole.isNotEmpty() || h.api.approval.isNotEmpty()) problems += "인증 예외에 역할 · 결재를 함께 적음: ${h.path}"
            }
            val openPaths = open.map { it.path }.toSet()
            for (p in PUBLIC_APIS - openPaths) {
                problems += if (handlers.any { it.path == p }) "목록에 있으나 인증 예외가 아님: $p" else "목록에 있으나 처리기가 없음: $p"
            }
            return problems
        }
    }
}
