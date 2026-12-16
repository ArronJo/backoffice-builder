package backoffice.log;

import backoffice.audit.pii.PiiType;

/**
 * 개인정보 한 값을 종류별로 가린다. 기준은 docs/08. 개인정보 마스킹 규칙.md §2 의
 * "개인(신용)정보 처리시스템" 칸 (docs/07. 개인정보 처리.md §2-2).
 * 이 샘플에서 규칙을 옮기지 않은 종류는 값 전체를 `<개인정보>` 로 바꾼다.
 */
public final class PiiMasker {

    public static final String REPLACEMENT = "<개인정보>";

    private PiiMasker() {
    }

    public static String mask(PiiType type, String value) {
        if (value == null) return null;
        return switch (type) {
            case RRN, FOREIGNER_RN -> digitsFromEnd(value, 1, 6);  // 뒤 6자리
            case PASSPORT -> chars(value, 2, 9);                    // 2~9번째
            case SECURITIES_NO -> chars(value, 2, 5);               // 앞 2~5자리
            case BANK_ACCOUNT -> digitsFromEnd(value, 2, 5);        // 뒤 2~5자리
            case CARD_NO -> card(value);                            // 9~12자리 + 마지막 번호
            case NAME_KO -> nameKo(value);                          // 가운데 1~3자리
            case NAME_EN -> nameEn(value);                          // 성을 제외한 모든 자리
            case CUSTOMER_ID -> chars(value, value.length() - 3, value.length()); // 뒤 4자리
            case PHONE -> digitsFromEnd(value, 1, 4);               // 뒤 4자리
            case EMAIL -> email(value);                             // 뒤 3자리 (@ 앞)
            // 운전면허 · 국가보훈번호 · 주소(세부주소) · 자유 형식은 이 샘플에 규칙을 옮기지 않았다
            case DRIVER_LICENSE, VETERAN_NO, ADDRESS, FREE_FORM -> REPLACEMENT;
        };
    }

    /** from~to 번째 글자(1부터)를 가린다 */
    private static String chars(String v, int from, int to) {
        StringBuilder b = new StringBuilder(v);
        for (int i = Math.max(from, 1); i <= Math.min(to, v.length()); i++) b.setCharAt(i - 1, '*');
        return b.toString();
    }

    /** 숫자만 뒤에서 세어 from~to 번째(1부터)를 가린다. 하이픈 등은 건너뛴다 */
    private static String digitsFromEnd(String v, int from, int to) {
        StringBuilder b = new StringBuilder(v);
        int n = 0;
        for (int i = v.length() - 1; i >= 0; i--) {
            if (!Character.isDigit(v.charAt(i))) continue;
            n++;
            if (n >= from && n <= to) b.setCharAt(i, '*');
        }
        return b.toString();
    }

    /** 숫자만 앞에서 세어 9~12번째와 마지막 숫자를 가린다 (docs/08. 개인정보 마스킹 규칙.md §2 — 카드번호는 숫자만 앞에서 센다) */
    private static String card(String v) {
        StringBuilder b = new StringBuilder(v);
        int total = (int) v.chars().filter(Character::isDigit).count();
        int n = 0;
        for (int i = 0; i < v.length(); i++) {
            if (!Character.isDigit(v.charAt(i))) continue;
            n++;
            if ((n >= 9 && n <= 12) || n == total) b.setCharAt(i, '*');
        }
        return b.toString();
    }

    /** 두 글자는 둘째 글자, 세 글자 이상은 첫 글자와 끝 글자를 남기고 가운데를 가린다 */
    private static String nameKo(String v) {
        if (v.length() <= 1) return v;
        if (v.length() == 2) return v.charAt(0) + "*";
        return v.charAt(0) + "*".repeat(v.length() - 2) + v.charAt(v.length() - 1);
    }

    /** 첫 쉼표 · 공백 앞(성)은 남기고, 뒤의 글자는 쉼표 · 공백을 빼고 모두 가린다 */
    private static String nameEn(String v) {
        int cut = v.length();
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) == ',' || v.charAt(i) == ' ') {
                cut = i;
                break;
            }
        }
        StringBuilder b = new StringBuilder(v);
        for (int i = cut; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c != ',' && c != ' ') b.setCharAt(i, '*');
        }
        return b.toString();
    }

    private static String email(String v) {
        int at = v.indexOf('@');
        if (at < 0) return REPLACEMENT;
        return chars(v.substring(0, at), at - 2, at) + v.substring(at);
    }
}
