package backoffice.server.web

import backoffice.pii.PiiReveal
import backoffice.server.pii.AccessRequests
import backoffice.server.pii.PiiScreen
import org.springframework.core.MethodParameter
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.http.HttpInputMessage
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.http.server.ServletServerHttpRequest
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice
import tools.jackson.databind.json.JsonMapper
import java.lang.reflect.Type

/** 처리기가 읽은 요청 DTO 를 감사 로그에 넘긴다 — 감사 로그는 DTO 의 `@Pii` 를 따라 가린다 (docs/09. 감사 로그/01. 요구사항.md §2-9) */
@ControllerAdvice
class RequestCapture : RequestBodyAdviceAdapter() {
    override fun supports(
        methodParameter: MethodParameter,
        targetType: Type,
        converterType: Class<out HttpMessageConverter<*>>,
    ) = true

    override fun afterBodyRead(
        body: Any,
        inputMessage: HttpInputMessage,
        parameter: MethodParameter,
        targetType: Type,
        converterType: Class<out HttpMessageConverter<*>>,
    ): Any {
        // inputMessage 는 ServletServerHttpRequest 가 아니라 Spring 이 감싼 값(EmptyBodyCheckingHttpInputMessage)이다 —
        // 그래서 지금 요청은 RequestContextHolder 에서 찾는다. 예전에는 타입 검사에 걸려 DTO 가 한 번도 넘어가지 않았다 (2026-12-07)
        val servlet = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
        servlet?.let { RequestContext.current(it)?.requestBody = body }
        return body
    }
}

/**
 * 원문 보기 1회 권한으로 나가는 응답 — 원문으로 쓰고, 노출된 개인정보 항목별 건수를 감사 로그 `piiView` 와 이 메뉴의 이력에 남긴다
 * (docs/07. 개인정보 처리.md §4-7 · §4-13 · §4-19). 다른 응답은 Jackson 의 `@Pii` 마스킹을 그대로 지난다 (§4-1).
 */
@ControllerAdvice
class RevealAdvice(
    private val mapper: JsonMapper,
    private val access: AccessRequests,
) : ResponseBodyAdvice<Any> {
    override fun supports(
        returnType: MethodParameter,
        converterType: Class<out HttpMessageConverter<*>>,
    ) = AnnotatedElementUtils.hasAnnotation(returnType.method!!, PiiScreen::class.java)

    override fun beforeBodyWrite(
        body: Any?,
        returnType: MethodParameter,
        selectedContentType: MediaType,
        selectedConverterType: Class<out HttpMessageConverter<*>>,
        request: ServerHttpRequest,
        response: ServerHttpResponse,
    ): Any? {
        val servlet = (request as? ServletServerHttpRequest)?.servletRequest ?: return body
        val ctx = RequestContext.current(servlet) ?: return body
        if (!ctx.reveal || body == null) return body
        val (tree, counts) = PiiReveal.run { mapper.valueToTree<tools.jackson.databind.JsonNode>(body) }
        val screen = AnnotatedElementUtils.findMergedAnnotation(returnType.method!!, PiiScreen::class.java)!!.value
        val items = counts.entries.associate { (t, n) -> t.label to n.toString() }
        ctx.piiView = mapOf("screen" to screen, "api" to ctx.path, "counts" to items)
        access.history(null, "VIEW", ctx.actor, screen, mapper.writeValueAsString(mapOf("api" to ctx.path, "counts" to items)))
        response.headers.set("Cache-Control", "no-store")
        return tree
    }
}
