package backoffice.log;

import ch.qos.logback.classic.pattern.ExtendedThrowableProxyConverter;
import ch.qos.logback.classic.pattern.RootCauseFirstThrowableProxyConverter;
import ch.qos.logback.classic.pattern.ThrowableProxyConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * 예외 출력(메시지 · 원인 예외 · 스택)을 개인정보 패턴으로 검사한다 (docs/07. 개인정보 처리.md §2-4).
 * Logback 의 예외 변환기 세 종류를 각각 감싼다 — logback.xml 에서 예외 이름 8개를 모두 이 클래스들로 등록한다.
 */
public final class MaskingThrowableConverters {

    private MaskingThrowableConverters() {
    }

    /** %ex · %exception · %throwable */
    public static class Plain extends ThrowableProxyConverter {
        @Override
        public String convert(ILoggingEvent event) {
            return PiiPatterns.redact(super.convert(event));
        }
    }

    /** %xEx · %xException · %xThrowable */
    public static class Extended extends ExtendedThrowableProxyConverter {
        @Override
        public String convert(ILoggingEvent event) {
            return PiiPatterns.redact(super.convert(event));
        }
    }

    /** %rEx · %rootException */
    public static class RootCauseFirst extends RootCauseFirstThrowableProxyConverter {
        @Override
        public String convert(ILoggingEvent event) {
            return PiiPatterns.redact(super.convert(event));
        }
    }
}
