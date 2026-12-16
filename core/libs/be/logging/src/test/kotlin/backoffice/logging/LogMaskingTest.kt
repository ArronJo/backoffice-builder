package backoffice.logging

import backoffice.logging.dto.Contact
import backoffice.logging.dto.CustomerCreateRequest
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.encoder.PatternLayoutEncoder
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.ConsoleAppender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.slf4j.LoggerFactory
import ch.qos.logback.classic.Logger as LbLogger

/** reference/log-masking/00. README.md §1 의 기대 출력과 같은지 본다 */
class LogMaskingTest {
    private val ctx = LoggerFactory.getILoggerFactory() as LoggerContext
    private val log = ctx.getLogger("LogMaskingMain")

    private fun render(
        msg: String,
        vararg args: Any?,
        ex: Throwable? = null,
    ): String {
        val appender = ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).getAppender("STDOUT") as ConsoleAppender<*>
        val event = LoggingEvent(LbLogger::class.java.name, log, Level.INFO, msg, ex, args)
        @Suppress("UNCHECKED_CAST")
        return String((appender as ConsoleAppender<ch.qos.logback.classic.spi.ILoggingEvent>).encoder.encode(event))
    }

    @Test
    fun `바인딩 값 · 문장 · 예외의 개인정보를 가린다`() {
        val req =
            CustomerCreateRequest(
                "홍길동",
                "010-1234-5678",
                "서울시 영등포구 63로 50",
                "VIP",
                "고객 주민번호 740421-1234567 확인",
                listOf(Contact("김연화", "kyh1234@example.com", "배우자")),
            )
        assertEquals(
            "INFO  LogMaskingMain - 고객 등록 요청 CustomerCreateRequest{name=홍*동, phone=010-1234-****, address=***, grade=VIP, " +
                "memo=고객 주민번호 <개인정보> 확인, contacts=[Contact{name=김*화, email=kyh1***@example.com, relation=배우자}]}\n",
            render("고객 등록 요청 {}", req),
        )
        assertEquals("INFO  LogMaskingMain - 문자 발송 대상 <개인정보>\n", render("문자 발송 대상 {}", "010-1234-5678"))
        assertEquals("INFO  LogMaskingMain - 주문 ORD-U261027-N000123 처리\n", render("주문 {} 처리", "ORD-U261027-N000123"))
        val out = render("등록 실패", ex = IllegalArgumentException("잘못된 주민번호 740421-1234567", IllegalStateException("DB 제약 위반: phone=010-9876-5432")))
        assertTrue("잘못된 주민번호 <개인정보>" in out && "phone=<개인정보>" in out && "740421" !in out && "9876" !in out, out)
    }

    @Test
    fun `자체 점검 — 모두 가리면 통과, 패턴에 예외 이름이 없는 appender 가 있으면 기동을 막는다`() {
        ArgumentRenderer.ownPackages = setOf("backoffice.")
        assertEquals(1, LogMaskingSelfTest.verify())
        val bad = ConsoleAppender<ch.qos.logback.classic.spi.ILoggingEvent>()
        bad.context = ctx
        bad.name = "BAD"
        bad.encoder =
            PatternLayoutEncoder().also {
                it.context = ctx
                it.pattern = "%msg%n"
                it.start()
            }
        bad.start()
        val root = ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
        root.addAppender(bad)
        try {
            val e = assertThrows<LogMaskingSelfTest.FailedException> { LogMaskingSelfTest.verify() }
            assertEquals("로그 마스킹 자체 점검 실패: appender BAD 가 원문을 찍는다", e.message)
        } finally {
            root.detachAppender(bad)
            bad.stop()
        }
    }
}
