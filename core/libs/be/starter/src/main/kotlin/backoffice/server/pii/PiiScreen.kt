package backoffice.server.pii

/**
 * 개인정보가 보이는 화면의 API — 원문 보기 1회 권한(`Pii-Reveal` 헤더)을 받는다 (docs/07. 개인정보 처리.md §4-7 · §4-8).
 * [value] 는 화면 이름 — 사용자의 원문 보기 접근 권한은 화면마다 결재로 받는다 (§4-11).
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class PiiScreen(
    val value: String,
)
