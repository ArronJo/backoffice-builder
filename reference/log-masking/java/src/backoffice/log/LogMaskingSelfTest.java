package backoffice.log;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.spi.AppenderAttachable;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 기동할 때 모든 appender 가 개인정보를 가리는지 실제로 찍어 보고 확인한다 (docs/07. 개인정보 처리.md §2-7).
 * 설정 파일의 이름 등록을 읽는 대신 가짜 개인정보를 넣은 이벤트를 encoder 로 바꿔 보므로,
 * 패턴 이름 누락 · Spring Boot 기본 설정의 덮어쓰기 · 예외 자동 덧붙임 · JSON 출력을 모두 잡는다.
 * 하나라도 원문이 나오면 예외를 던져 기동을 막는다.
 */
public final class LogMaskingSelfTest {

    // 패턴에 걸리는 가짜 값 — 실제 사람의 번호가 아니다
    private static final String FAKE_RRN = "800101-1000001";
    private static final String FAKE_PHONE = "010-0000-0001";

    private LogMaskingSelfTest() {
    }

    /** @return 확인한 appender 수 */
    public static int verify() {
        LoggerContext ctx = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger probe = ctx.getLogger("log-masking-self-test");
        var cause = new IllegalStateException("cause " + FAKE_PHONE);
        ILoggingEvent event = new LoggingEvent(Logger.class.getName(), probe, Level.ERROR,
                "self-test " + FAKE_RRN + " {}", new IllegalArgumentException("ex " + FAKE_RRN, cause),
                new Object[]{FAKE_PHONE});

        Map<Appender<ILoggingEvent>, Boolean> seen = new IdentityHashMap<>();
        for (Logger logger : ctx.getLoggerList()) collect(logger, seen);
        if (seen.isEmpty()) throw new IllegalStateException("로그 마스킹 자체 점검 실패: appender 가 없다");

        for (Appender<ILoggingEvent> appender : seen.keySet()) {
            if (!(appender instanceof OutputStreamAppender<ILoggingEvent> out)) {
                throw new IllegalStateException("로그 마스킹 자체 점검 실패: 확인할 수 없는 appender " + appender.getName());
            }
            String text = new String(out.getEncoder().encode(event), StandardCharsets.UTF_8);
            if (text.contains(FAKE_RRN) || text.contains(FAKE_PHONE)) {
                throw new IllegalStateException("로그 마스킹 자체 점검 실패: appender " + appender.getName() + " 가 원문을 찍는다");
            }
        }
        return seen.size();
    }

    // AsyncAppender 처럼 다른 appender 를 감싼 것은 안쪽까지 따라간다
    private static void collect(AppenderAttachable<ILoggingEvent> holder, Map<Appender<ILoggingEvent>, Boolean> seen) {
        for (Iterator<Appender<ILoggingEvent>> it = holder.iteratorForAppenders(); it.hasNext(); ) {
            Appender<ILoggingEvent> a = it.next();
            if (a instanceof AppenderAttachable<?>) {
                @SuppressWarnings("unchecked")
                var inner = (AppenderAttachable<ILoggingEvent>) a;
                collect(inner, seen);
            } else {
                seen.put(a, Boolean.TRUE);
            }
        }
    }
}
