package backoffice.server.web

import backoffice.server.auth.MinRole
import backoffice.server.business.Business

/**
 * 공통 라이브러리를 지나는 API — 모든 `/api/` 처리기에 붙는다. 붙지 않은 처리기가 있으면 기동을 막는다 (빠뜨리면 닫히는 쪽).
 *
 * @property minRole 쓸 수 있는 가장 낮은 역할. 비어 있으면 로그인하지 않아도 된다(`public`)는 뜻이 아니라 [public] 을 따로 적는다
 * @property action 감사 로그 행위 코드. 비우면 API 명(경로)이다 (docs/09. 감사 로그/02. 레코드.md §2)
 * @property approval 결재가 필요한 기능 이름 — `사용자` 는 결재로 받은 권한이 있어야 쓴다 (docs/14. 빌더 구조.md §6-6)
 * @property public 로그인하지 않아도 부를 수 있다 (1회용 번호 · 로그인 · 최초 등록 · 세션 상태)
 * @property passwordChange 비밀번호를 바꿔야 하는 상태에서도 부를 수 있다 (docs/03. 로그인.md §2-5 · docs/04. 비밀번호.md §3-3)
 * @property service BO 세션 대신 서비스 서버 서명으로 인증한다 — [ApiCatalog.SERVICE_APIS] 와 정확히 같아야 기동한다
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class BackofficeApi(
    val minRole: Array<MinRole> = [],
    val action: String = "",
    val approval: String = "",
    val public: Boolean = false,
    val passwordChange: Boolean = false,
    val service: Boolean = false,
)

/** 한 페이지 — 건수는 10 · 25 · 50 중 하나 (docs/16. 화면.md §3-1) */
data class Page<T>(
    val items: List<T>,
    val page: Int,
    val size: Int,
    val total: Int,
) {
    companion object {
        val SIZES = setOf(10, 25, 50)

        fun <T> of(
            items: List<T>,
            page: Int,
            size: Int,
        ) = Page(items, page, size, items.size)

        /** 쪽 번호의 상한 — 건수와 곱해도 정수 범위 안이다 */
        const val MAX_PAGE = 1_000_000

        /** 쪽 번호 · 건수를 함께 본다. @return 1 이상으로 맞춘 쪽 번호 */
        fun check(
            page: Int,
            size: Int,
        ): Int {
            checkSize(size)
            if (page > MAX_PAGE) throw ApiException.invalid("쪽 번호가 올바르지 않습니다.")
            return page.coerceAtLeast(1)
        }

        fun checkSize(size: Int) {
            if (size !in SIZES) throw ApiException.invalid("한 페이지 건수는 10 · 25 · 50 중 하나입니다.")
        }
    }
}

/** 업무 메뉴 (docs/14. 빌더 구조.md §6) — 생성 코드의 `Menus` 가 [MenuCatalog] 로 내놓는다 */
data class Menu(
    val id: String,
    val name: String,
    val order: Int,
    val features: Map<String, Feature>,
    /** 대시보드 카드가 있는가 — 카드는 `/api/<id>/dashboard` 가 `list` 권한으로 돌려준다 (docs/14. 빌더 구조.md §6-14) */
    val dashboard: Boolean = false,
    /** 본인 · 부서 범위 메뉴면 그 범위 — `all` 이면 null (docs/14. 빌더 구조.md §6-10) */
    val scope: Scope? = null,
) {
    data class Feature(
        val minRole: MinRole,
        val approval: Boolean,
    )

    /** [table] 의 [column] 값이 세션의 [type] 값과 같은 행만 다룬다. 이름은 SQL 에 그대로 들어간다 — 정의 검사를 지난 생성 코드의 상수만 넣는다 */
    data class Scope(
        val type: Business.Scope,
        val table: String,
        val column: String,
    )
}

/** 대시보드 최근 목록 카드의 칸 — 화면이 머리글로 쓴다 (docs/14. 빌더 구조.md §6-14) */
data class DashboardColumn(
    val key: String,
    val label: String,
)

fun interface MenuCatalog {
    fun menus(): List<Menu>
}

/**
 * 화면에 돌려주는 오류 — `{"code": …, "message": …}`. [result] 는 감사 로그의 `result` (docs/09. 감사 로그/02. 레코드.md §5).
 * 메시지에는 입력값을 넣지 않는다 — 칸 이름과 위반 내용만 (docs/07. 개인정보 처리.md §2-5).
 */
open class ApiException(
    val status: Int,
    val code: String,
    override val message: String,
    val result: String,
    val extra: Map<String, Any?> = emptyMap(),
) : RuntimeException(message) {
    companion object {
        fun invalid(message: String) = ApiException(400, "INVALID", message, "INVALID")

        fun denied(message: String = "권한이 없습니다.") = ApiException(403, "DENIED", message, "DENIED")

        fun notFound(message: String = "대상을 찾을 수 없습니다.") = ApiException(404, "NOT_FOUND", message, "INVALID")
    }
}
