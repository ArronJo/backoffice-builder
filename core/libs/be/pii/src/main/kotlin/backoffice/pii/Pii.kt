package backoffice.pii

/**
 * 이 칸은 개인정보다 — 응답 · 감사 로그 · 서버 로그에서 [value] 종류의 규칙으로 가린다
 * (docs/07. 개인정보 처리.md §4-1-1 · docs/09. 감사 로그/01. 요구사항.md §2-9 ~ §2-15).
 * 붙이지 않은 칸은 개인정보로 보지 않는다. 대상을 FIELD 하나로 둬 data class 의 val 에 붙여도 JVM 필드에 붙는다.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FIELD)
@MustBeDocumented
annotation class Pii(
    val value: PiiType,
)
