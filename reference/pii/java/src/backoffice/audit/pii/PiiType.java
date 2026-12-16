package backoffice.audit.pii;

/**
 * 개인정보 종류. 마스킹 규칙은 docs/08. 개인정보 마스킹 규칙.md §2 의 처리시스템 칸.
 * 괄호 안 번호는 그 문서의 항목 번호다.
 */
public enum PiiType {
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
    ADDRESS("주소", "2-14"),
    /** 자유 형식(Map 등) · 외부 클래스 — 값 전체를 `<개인정보>` 로 바꾼다 (docs/09. 감사 로그/01. 요구사항.md §2-15) */
    FREE_FORM("자유 형식", null);

    private final String label;
    private final String ruleRef;

    PiiType(String label, String ruleRef) {
        this.label = label;
        this.ruleRef = ruleRef;
    }

    public String label() { return label; }

    /** 마스킹 규칙 문서의 항목 번호. 규칙이 없으면 null */
    public String ruleRef() { return ruleRef; }
}
