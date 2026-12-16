package backoffice.server.web

import backoffice.server.auth.MinRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 인증 예외는 고정 목록과 정확히 같아야 한다 (docs/02. API 규칙.md §6-6) */
class PublicApisTest {
    private val lib = "backoffice.server.auth.AuthController"

    private fun listed() = ApiCatalog.PUBLIC_APIS.map { ApiCatalog.Handler(it, BackofficeApi(public = true), lib) }

    @Test
    fun `목록과 같으면 문제가 없다`() {
        val business = ApiCatalog.Handler("/api/thing/list", BackofficeApi(minRole = arrayOf(MinRole.USER)), "com.acme.ThingController")
        assertEquals(emptyList<String>(), ApiCatalog.publicProblems(listed() + business))
    }

    @Test
    fun `목록에 없는 경로를 열면 막는다`() {
        val extra = ApiCatalog.Handler("/api/auth/whoami", BackofficeApi(public = true), lib)
        assertEquals(listOf("목록에 없는 인증 예외: /api/auth/whoami"), ApiCatalog.publicProblems(listed() + extra))
    }

    @Test
    fun `업무 코드는 인증 예외를 쓸 수 없다`() {
        val handlers = listed().map { if (it.path == "/api/health") it.copy(owner = "com.acme.HealthController") else it }
        assertEquals(listOf("공통 라이브러리 밖의 인증 예외: /api/health (com.acme.HealthController)"), ApiCatalog.publicProblems(handlers))
    }

    @Test
    fun `인증 예외에 역할 · 결재를 함께 적으면 막는다`() {
        val handlers = listed().map { if (it.path == "/api/health") it.copy(api = BackofficeApi(public = true, minRole = arrayOf(MinRole.USER))) else it }
        assertEquals(listOf("인증 예외에 역할 · 결재를 함께 적음: /api/health"), ApiCatalog.publicProblems(handlers))
    }

    @Test
    fun `목록에 있는데 처리기가 없거나 닫혀 있으면 막는다`() {
        val closed = listed().map { if (it.path == "/api/health") it.copy(api = BackofficeApi(minRole = arrayOf(MinRole.USER))) else it }
        assertEquals(listOf("목록에 있으나 인증 예외가 아님: /api/health"), ApiCatalog.publicProblems(closed))
        val missing = listed().filter { it.path != "/api/health" }
        assertTrue(ApiCatalog.publicProblems(missing).contains("목록에 있으나 처리기가 없음: /api/health"))
    }
}
