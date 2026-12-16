package backoffice.server.web

import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.HttpMediaTypeException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
import org.springframework.web.multipart.support.MissingServletRequestPartException
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * 오류 응답 — `{"code", "message", …}`. 감사 로그의 `result` 는 예외가 정한다.
 * 서버 오류의 내부 사정(예외 메시지 · 스택)은 응답에 싣지 않는다 — 서버 로그에만 (마스킹을 지난다).
 */
@RestControllerAdvice
class ErrorAdvice {
    private val log = LoggerFactory.getLogger(ErrorAdvice::class.java)

    @ExceptionHandler(ApiException::class)
    fun api(
        e: ApiException,
        req: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> {
        RequestContext.current(req)?.let {
            it.result = e.result
            // 화면은 1회용 번호를 받자마다 봉투를 만든다 — 봉투를 못 열거나 번호가 없으면 화면 밖에서 만든 요청이다 (docs/01. 접근 통제.md §2-3-3)
            if (e.code in ABNORMAL_CODES) it.abnormal = e.code
        }
        return ResponseEntity.status(e.status).body(mapOf("code" to e.code, "message" to e.message) + e.extra)
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(req: HttpServletRequest) = api(ApiException.invalid("요청 형식이 올바르지 않습니다."), req)

    /** JSON 이 아닌 본문 형식(text/plain · form · xml · 없음) — 서버 오류가 아니라 요청 오류다 */
    @ExceptionHandler(HttpMediaTypeException::class)
    fun mediaType(req: HttpServletRequest) = api(ApiException(415, "INVALID", "요청 형식이 올바르지 않습니다.", "INVALID"), req)

    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun method(req: HttpServletRequest) = api(ApiException(405, "METHOD", "POST 로만 부를 수 있습니다.", "INVALID"), req).also { RequestContext.current(req)?.abnormal = "METHOD" }

    @ExceptionHandler(MaxUploadSizeExceededException::class)
    fun tooLarge(req: HttpServletRequest) = api(ApiException(413, "TOO_LARGE", "파일은 30MB 까지 올릴 수 있습니다.", "INVALID"), req)

    @ExceptionHandler(MultipartException::class, MissingServletRequestPartException::class, MissingServletRequestParameterException::class)
    fun badUpload(req: HttpServletRequest) = api(ApiException.invalid("요청 형식이 올바르지 않습니다."), req)

    /** 숫자 자리에 글자를 보낸 것 같은 값 형식 오류 — 서버 오류가 아니라 요청 오류다. 입력값은 응답 · 로그에 싣지 않는다 */
    @ExceptionHandler(org.springframework.beans.TypeMismatchException::class)
    fun badValue(req: HttpServletRequest) = api(ApiException.invalid("요청 형식이 올바르지 않습니다."), req)

    @ExceptionHandler(NoResourceFoundException::class)
    fun notFound(req: HttpServletRequest) = api(ApiException.notFound("없는 API 입니다."), req).also { RequestContext.current(req)?.abnormal = "NO_API" }

    @ExceptionHandler(Exception::class)
    fun other(
        e: Exception,
        req: HttpServletRequest,
    ): ResponseEntity<Map<String, Any?>> {
        val ctx = RequestContext.current(req)
        log.error("처리 중 오류 — API={}", ctx?.action ?: req.requestURI, e)
        ctx?.result = "ERROR"
        return ResponseEntity.status(500).body(mapOf("code" to "ERROR", "message" to "처리 중 오류가 발생했습니다."))
    }

    companion object {
        /** 화면이 만들지 않는 오류 코드 — 봉투 위변조 · 1회용 번호 없음 · 재사용 */
        val ABNORMAL_CODES = setOf("ENVELOPE", "NONCE")
    }
}
