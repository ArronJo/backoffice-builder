package backoffice.server.web

import jakarta.servlet.RequestDispatcher
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.webmvc.error.ErrorController
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * `/error` — 스프링 기본 오류 처리기를 대신한다. 기본 처리기는 직접 부르면 500 과 내부 꼴(`status: 999`)을 내놓는다.
 * 서블릿 컨테이너가 넘긴 오류는 그 상태 코드로, 직접 부른 요청은 없는 주소로 답한다. 본문은 다른 오류 응답과 같은 꼴이다
 */
@RestController
class ErrorPath : ErrorController {
    @RequestMapping("/error")
    fun error(req: HttpServletRequest): ResponseEntity<Map<String, String>> {
        val status = (req.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) as? Int)?.takeIf { it in CLIENT_OR_SERVER } ?: NOT_FOUND
        val body =
            when {
                status == NOT_FOUND -> mapOf("code" to "NOT_FOUND", "message" to "없는 주소입니다.")
                status < SERVER -> mapOf("code" to "INVALID", "message" to "요청 형식이 올바르지 않습니다.")
                else -> mapOf("code" to "ERROR", "message" to "처리 중 오류가 발생했습니다.")
            }
        return ResponseEntity.status(status).body(body)
    }

    private companion object {
        const val NOT_FOUND = 404
        const val SERVER = 500
        val CLIENT_OR_SERVER = 400..599
    }
}
