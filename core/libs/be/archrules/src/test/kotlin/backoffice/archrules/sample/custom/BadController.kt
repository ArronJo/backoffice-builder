package backoffice.archrules.sample.custom

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Async
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.security.MessageDigest

/** 규칙마다 하나씩 어긴 확장 파일 — 규칙이 실제로 잡는지 본다 */
@RestController
class BadController(
    private val jdbc: JdbcTemplate,
) {
    @PostMapping("/api/bad/text")
    fun text(): String = "x"

    @PostMapping("/api/bad/map")
    fun map(): Map<String, String> = mapOf("a" to "b")

    @Async
    fun later() {
        Thread { jdbc.execute("DELETE FROM customer") }.start()
    }

    fun digest() = MessageDigest.getInstance("MD5")
}
