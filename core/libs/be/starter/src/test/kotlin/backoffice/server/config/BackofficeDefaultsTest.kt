package backoffice.server.config

import jakarta.servlet.http.Part
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.servlet.autoconfigure.MultipartAutoConfiguration
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.multipart.MultipartResolver

/** 보안 스캔(2026-12-17 F10) 회귀 시험 — /api/ 밖 주소로 보낸 multipart 본문이 어떤 검사도 지나기 전에 메모리에 오르지 않는다 */
class BackofficeDefaultsTest {
    @Test
    fun `multipart 본문은 받자마자 읽지 않고 처리기가 부를 때 읽는다`() {
        WebApplicationContextRunner()
            .withInitializer(
                ApplicationContextInitializer<ConfigurableApplicationContext> {
                    BackofficeDefaults().postProcessEnvironment(it.environment, SpringApplication())
                },
            ).withConfiguration(AutoConfigurations.of(MultipartAutoConfiguration::class.java))
            .run { ctx ->
                var parsed = false
                val request =
                    object : MockHttpServletRequest("POST", "/x") {
                        override fun getParts(): Collection<Part> {
                            parsed = true
                            return super.getParts()
                        }
                    }
                request.contentType = "multipart/form-data; boundary=x"
                // DispatcherServlet 이 처리기를 찾기 전에 부르는 자리 (checkMultipart)
                val resolved = ctx.getBean(MultipartResolver::class.java).resolveMultipart(request)
                assertFalse(parsed, "처리기를 찾기 전에 multipart 본문을 읽었다")
                resolved.getFile("file")
                assertTrue(parsed, "처리기가 파일을 부를 때 multipart 본문을 읽지 않았다")
            }
    }
}
