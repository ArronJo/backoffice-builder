package backoffice.audit.pii

/**
 * 이 필드는 개인정보다. 감사 로그에 남길 때 종류별 규칙으로 가린다 (docs/09. 감사 로그/01. 요구사항.md §2-9).
 * 붙이지 않은 필드는 그대로 남는다 — 단 값에서 개인정보 패턴이 보이면 `<개인정보>` 로 바뀐다 (docs/09. 감사 로그/01. 요구사항.md §2-7).
 *
 * 대상을 FIELD 하나로 둔다. 그래야 `data class` 생성자의 `val` 에 붙여도 JVM 필드에 붙고,
 * Java 리플렉션으로 읽을 수 있다.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FIELD)
annotation class Pii(val value: PiiType)
