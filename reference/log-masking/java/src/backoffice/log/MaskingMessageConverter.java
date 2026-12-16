package backoffice.log;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.slf4j.helpers.MessageFormatter;

/**
 * Logback 의 %msg 를 바꿔 끼우는 변환기 (docs/07. 개인정보 처리.md §2-3).
 * 1) 바인딩 값({} 자리)을 ArgumentRenderer 로 먼저 가린 뒤 메시지를 조립하고
 * 2) 조립된 문장 전체에서 개인정보 패턴을 `<개인정보>` 로 바꾼다.
 * logback.xml 에 등록하면 이 앱의 모든 로거(프레임워크 포함)가 이 변환기를 지난다.
 */
public class MaskingMessageConverter extends MessageConverter {

    private final ArgumentRenderer renderer = new ArgumentRenderer("backoffice.");

    @Override
    public String convert(ILoggingEvent event) {
        Object[] args = event.getArgumentArray();
        String message;
        if (args == null || args.length == 0) {
            message = event.getFormattedMessage();
        } else {
            Object[] masked = new Object[args.length];
            for (int i = 0; i < args.length; i++) masked[i] = renderer.render(args[i]);
            message = MessageFormatter.basicArrayFormat(event.getMessage(), masked);
        }
        return PiiPatterns.redact(message);
    }
}
