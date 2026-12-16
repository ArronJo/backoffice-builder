package backoffice.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.Appender
import ch.qos.logback.core.OutputStreamAppender
import ch.qos.logback.core.spi.AppenderAttachable
import org.slf4j.LoggerFactory
import java.util.IdentityHashMap

/**
 * 기동 자체 점검 — 가짜 개인정보를 넣은 로그 이벤트를 모든 appender 의 encoder 로 실제로 바꿔 보고,
 * 원문이 하나라도 나오면 기동을 막는다 (docs/07. 개인정보 처리.md §2-7). 설정 파일의 이름 등록을 읽어 판단하지 않는다.
 */
object LogMaskingSelfTest {
    // 패턴에 걸리는 가짜 값 — 실제 사람의 번호가 아니다
    private const val FAKE_RRN = "800101-1000001"
    private const val FAKE_PHONE = "010-0000-0001"

    class FailedException(
        message: String,
    ) : IllegalStateException(message)

    /** @return 확인한 appender 수 */
    fun verify(): Int {
        val ctx = LoggerFactory.getILoggerFactory() as LoggerContext
        val probe = ctx.getLogger("log-masking-self-test")
        val cause = IllegalStateException("cause $FAKE_PHONE")
        val event: ILoggingEvent =
            LoggingEvent(
                Logger::class.java.name,
                probe,
                Level.ERROR,
                "self-test $FAKE_RRN {}",
                IllegalArgumentException("ex $FAKE_RRN", cause),
                arrayOf(FAKE_PHONE),
            )
        val seen = IdentityHashMap<Appender<ILoggingEvent>, Boolean>()
        for (logger in ctx.loggerList) collect(logger, seen)
        if (seen.isEmpty()) throw FailedException("로그 마스킹 자체 점검 실패: appender 가 없다")
        for (appender in seen.keys) {
            val out =
                appender as? OutputStreamAppender<ILoggingEvent>
                    ?: throw FailedException("로그 마스킹 자체 점검 실패: 확인할 수 없는 appender ${appender.name}")
            val text = String(out.encoder.encode(event), Charsets.UTF_8)
            if (FAKE_RRN in text || FAKE_PHONE in text) {
                throw FailedException("로그 마스킹 자체 점검 실패: appender ${appender.name} 가 원문을 찍는다")
            }
        }
        return seen.size
    }

    // AsyncAppender 처럼 다른 appender 를 감싼 것은 안쪽까지 따라간다
    private fun collect(
        holder: AppenderAttachable<ILoggingEvent>,
        seen: IdentityHashMap<Appender<ILoggingEvent>, Boolean>,
    ) {
        val it = holder.iteratorForAppenders()
        while (it.hasNext()) {
            val a = it.next()
            @Suppress("UNCHECKED_CAST")
            if (a is AppenderAttachable<*>) collect(a as AppenderAttachable<ILoggingEvent>, seen) else seen[a] = true
        }
    }
}
