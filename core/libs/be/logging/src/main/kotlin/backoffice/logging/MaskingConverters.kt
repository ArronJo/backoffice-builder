package backoffice.logging

import backoffice.pii.Pii
import backoffice.pii.PiiMasker
import backoffice.pii.PiiPatterns
import ch.qos.logback.classic.pattern.ExtendedThrowableProxyConverter
import ch.qos.logback.classic.pattern.MessageConverter
import ch.qos.logback.classic.pattern.RootCauseFirstThrowableProxyConverter
import ch.qos.logback.classic.pattern.ThrowableProxyConverter
import ch.qos.logback.classic.spi.ILoggingEvent
import org.slf4j.helpers.MessageFormatter
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/**
 * Logback 의 `%msg` 를 바꿔 끼운다 (docs/07. 개인정보 처리.md §2-3).
 * 1) 바인딩 값(`{}` 자리)을 먼저 가린 뒤 메시지를 조립하고 2) 조립된 문장 전체에서 개인정보 패턴을 `<개인정보>` 로 바꾼다.
 */
class MaskingMessageConverter : MessageConverter() {
    override fun convert(event: ILoggingEvent): String {
        val args = event.argumentArray
        val message =
            if (args.isNullOrEmpty()) {
                event.formattedMessage
            } else {
                MessageFormatter.basicArrayFormat(event.message, Array(args.size) { ArgumentRenderer.render(args[it]) })
            }
        // 줄바꿈은 글자로 바꾼다 — 요청 값(맵 열쇠 등)에 든 CR · LF 로 가짜 로그 줄을 쓰지 못하게 (보안 스캔, 2026-12-11)
        return (PiiPatterns.redact(message) ?: "").replace("\r", "\\r").replace("\n", "\\n")
    }
}

/** 예외 출력(메시지 · 원인 예외 · 스택)을 개인정보 패턴으로 검사한다 (docs/07. 개인정보 처리.md §2-4) */
object MaskingThrowableConverters {
    /** `%ex` · `%exception` · `%throwable` · Spring Boot `%wex` */
    class Plain : ThrowableProxyConverter() {
        override fun convert(event: ILoggingEvent): String = PiiPatterns.redact(super.convert(event)) ?: ""
    }

    /** `%xEx` · `%xException` · `%xThrowable` · Spring Boot `%wEx` */
    class Extended : ExtendedThrowableProxyConverter() {
        override fun convert(event: ILoggingEvent): String = PiiPatterns.redact(super.convert(event)) ?: ""
    }

    /** `%rEx` · `%rootException` */
    class RootCauseFirst : RootCauseFirstThrowableProxyConverter() {
        override fun convert(event: ILoggingEvent): String = PiiPatterns.redact(super.convert(event)) ?: ""
    }
}

/**
 * 로그 바인딩 값 하나를 문자열로 바꾼다. 우리 DTO 는 칸을 하나씩 읽어 `@Pii` 칸을 가린다 — DTO 의 toString() 은 쓰지 않는다.
 * 우리 DTO = [ownPackages] 로 시작하는 패키지의 클래스. 공통 라이브러리가 기동할 때 업무 프로젝트의 패키지를 더한다.
 */
object ArgumentRenderer {
    @Volatile
    var ownPackages: Set<String> = setOf("backoffice.")

    fun render(value: Any?): String = render(value, null, IdentityHashMap())

    private fun render(
        value: Any?,
        pii: Pii?,
        visiting: IdentityHashMap<Any, Boolean>,
    ): String =
        when {
            value == null -> "null"
            value is Collection<*> -> value.joinToString(", ", "[", "]") { render(it, pii, visiting) }
            value is Array<*> -> value.joinToString(", ", "[", "]") { render(it, pii, visiting) }
            pii != null -> PiiMasker.mask(pii.value, value.toString()) ?: "null"
            isOwnDto(value.javaClass) -> renderDto(value, visiting)
            else -> value.toString()
        }

    private fun renderDto(
        dto: Any,
        visiting: IdentityHashMap<Any, Boolean>,
    ): String {
        if (visiting.put(dto, true) != null) return dto.javaClass.simpleName + "{…}"
        val parts =
            dto.javaClass.declaredFields
                .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
                .map { f ->
                    val v =
                        runCatching {
                            f.trySetAccessible()
                            f.get(dto)
                        }.getOrElse { PiiMasker.REPLACEMENT }
                    f.name + "=" + render(v, f.getAnnotation(Pii::class.java), visiting)
                }
        visiting.remove(dto)
        return parts.joinToString(", ", dto.javaClass.simpleName + "{", "}")
    }

    private fun isOwnDto(c: Class<*>): Boolean = !c.isEnum && ownPackages.any { c.name.startsWith(it) }
}
