package backoffice.log;

import backoffice.api.CustomerCreateRequest;
import backoffice.api.CustomerCreateRequest.Contact;
import backoffice.audit.pii.PiiType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/** 1) 마스킹 규칙을 08 문서의 예시와 대조하고 2) 실제 로그 출력을 보여 준다 */
public class LogMaskingMain {

    private static final Logger log = LoggerFactory.getLogger(LogMaskingMain.class);

    public static void main(String[] args) {
        // 0) 기동 자체 점검 — 원문을 찍는 appender 가 있으면 여기서 예외로 멈춘다
        int checked = LogMaskingSelfTest.verify();
        System.out.println("로그 마스킹 자체 점검: 통과 (appender " + checked + "개)");

        // 1) docs/08. 개인정보 마스킹 규칙.md §2 의 예시와 같은지
        Object[][] cases = {
                {PiiType.RRN, "740421-1234567", "740421-1******"},
                {PiiType.FOREIGNER_RN, "020421-7123456", "020421-7******"},
                {PiiType.PASSPORT, "M12345678", "M********"},
                {PiiType.SECURITIES_NO, "123456789", "1****6789"},
                {PiiType.BANK_ACCOUNT, "1234567899", "12345****9"},
                {PiiType.CARD_NO, "1234-5678-9012-0001", "1234-5678-****-000*"},
                {PiiType.CARD_NO, "3123-456789-01234", "3123-4567**-**23*"},
                {PiiType.NAME_KO, "김화", "김*"},
                {PiiType.NAME_KO, "김연화", "김*화"},
                {PiiType.NAME_KO, "을지문덕", "을**덕"},
                {PiiType.NAME_KO, "강아지풀잎", "강***잎"},
                {PiiType.NAME_EN, "Kim, Minsoo Lee", "Kim, ****** ***"},
                {PiiType.CUSTOMER_ID, "1069431234", "106943****"},
                {PiiType.PHONE, "010-789-1234", "010-789-****"},
                {PiiType.EMAIL, "abcdef@example.com", "abc***@example.com"},
        };
        int ng = 0;
        for (Object[] c : cases) {
            String got = PiiMasker.mask((PiiType) c[0], (String) c[1]);
            boolean ok = got.equals(c[2]);
            if (!ok) ng++;
            System.out.printf("%s %-13s %s → %s%n", ok ? "OK" : "NG", c[0], c[2], got);
        }
        System.out.println("규칙 대조: " + (ng == 0 ? "전부 일치" : "불일치 " + ng + "건"));
        System.out.println();

        // 2) 실제 로그 출력
        var req = new CustomerCreateRequest("홍길동", "010-1234-5678", "서울시 영등포구 63로 50", "VIP",
                "고객 주민번호 740421-1234567 확인",
                List.of(new Contact("김연화", "kyh1234@example.com", "배우자")));
        log.info("고객 등록 요청 {}", req);                          // DTO — @Pii 필드를 종류별로 가림
        log.info("문자 발송 대상 {}", "010-1234-5678");               // 문자열 — 패턴으로 잡음
        log.info("메모 확인: 고객 주민번호 740421-1234567");           // 바인딩 없음 — 패턴으로 잡음
        log.info("주문 {} 처리", "ORD-U261027-N000123");             // 업무 번호 — 잡히지 않아야 함
        log.info("담당자 이름 {}", "홍길동");                         // 문자열 이름 — 잡지 못한다 (모양이 없다)

        // 3) 예외 — 메시지 · 원인 예외의 개인정보 패턴을 가린다 (docs/07. 개인정보 처리.md §2-4)
        var cause = new IllegalStateException("DB 제약 위반: phone=010-9876-5432");
        log.error("등록 실패", new IllegalArgumentException("잘못된 주민번호 740421-1234567", cause));
    }
}
