package backoffice.pii

/**
 * 개인정보 종류. 마스킹 규칙은 docs/08. 개인정보 마스킹 규칙.md §2 의 "개인(신용)정보 처리시스템" 칸.
 * [ruleRef] 는 그 문서의 항목 번호다. 정의 파일의 `pii:` 값은 이 이름만 받는다 (docs/14. 빌더 구조.md §5-3-2).
 */
enum class PiiType(
    val label: String,
    val ruleRef: String?,
) {
    RRN("주민등록번호", "2-1"),
    FOREIGNER_RN("외국인등록번호", "2-2"),
    DRIVER_LICENSE("운전면허번호", "2-3"),
    PASSPORT("여권번호", "2-4"),
    SECURITIES_NO("증권번호", "2-5"),
    BANK_ACCOUNT("은행계좌번호", "2-6"),
    CARD_NO("카드번호", "2-7"),
    NAME_KO("이름(국문)", "2-8"),
    NAME_EN("이름(영문)", "2-9"),
    CUSTOMER_ID("고객ID", "2-10"),
    PHONE("전화번호", "2-11"),
    VETERAN_NO("국가보훈번호", "2-12"),
    EMAIL("e-mail", "2-13"),

    /** 기본주소(도로명까지) — 가리지 않는다 (docs/08. 개인정보 마스킹 규칙.md §3-1) */
    ADDRESS_BASE("주소(기본)", "2-14"),

    /** 세부주소, 또는 기본 · 세부가 섞인 주소 — 전체를 `***` 로 (docs/08. 개인정보 마스킹 규칙.md §3-1) */
    ADDRESS_DETAIL("주소(세부)", "2-14"),

    /** ID — 처리시스템 칸에 규칙이 없어 `<개인정보>` 로 바꾼다 (docs/07. 개인정보 처리.md §2-2) */
    ID("ID", "2-15"),

    /** 파일 이름 — 확장자 앞 이름의 첫 · 끝 글자만 남긴다 (docs/08. 개인정보 마스킹 규칙.md §3-4, 자체 판정) */
    FILE_NAME("파일 이름", null),

    /** 자유 형식(Map 등) · 외부 클래스 — 값 전체를 `<개인정보>` 로 바꾼다 (docs/09. 감사 로그/01. 요구사항.md §2-15) */
    FREE_FORM("자유 형식", null),
}
