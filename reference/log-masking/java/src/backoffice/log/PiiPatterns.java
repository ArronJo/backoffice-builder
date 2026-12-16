package backoffice.log;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 출력될 문장 전체에서 개인정보 모양을 찾아 그 부분만 `<개인정보>` 로 바꾼다
 * (docs/07. 개인정보 처리.md §2-3). 어떤 값인지 알 수 없는 문자열의 안전망이다.
 * 이름 · 주소처럼 모양이 정해지지 않은 값은 잡지 못한다.
 */
public final class PiiPatterns {

    // 앞뒤가 숫자가 아니어야 한다 — 더 긴 숫자의 일부를 잘못 잡지 않게
    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("(?<!\\d)\\d{6}-?[1-8]\\d{6}(?!\\d)"),                    // 주민 · 외국인등록번호
            Pattern.compile("(?<!\\d)01[016789]-?\\d{3,4}-?\\d{4}(?!\\d)"),            // 휴대폰번호
            Pattern.compile("(?<!\\d)\\d{4}-?\\d{4}-?\\d{4}-?\\d{4}(?!\\d)"),          // 카드번호 16자리
            Pattern.compile("(?<!\\d)3[47]\\d{2}-?\\d{6}-?\\d{5}(?!\\d)"),             // 카드번호 15자리 (아멕스)
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"));      // e-mail

    private PiiPatterns() {
    }

    public static String redact(String text) {
        if (text == null) return null;
        String out = text;
        for (Pattern p : PATTERNS) out = p.matcher(out).replaceAll(PiiMasker.REPLACEMENT);
        return out;
    }
}
