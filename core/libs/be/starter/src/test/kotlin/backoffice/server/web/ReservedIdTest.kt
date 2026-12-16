package backoffice.server.web

import backoffice.server.auth.PasswordRule
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 새 ID 금지어 — 금지어 뒤에 숫자만 붙은 꼴 (docs/05. 계정 그룹.md §4-5) */
class ReservedIdTest {
    @Test
    fun `금지어와 금지어 + 숫자는 막고, 글자가 붙으면 받는다`() {
        for (bad in listOf("admin", "ADMIN01", "test123", "guest", "user0001", "administrator", "root12345")) assertNotNull(PasswordRule.newIdViolation(bad), bad)
        for (ok in listOf("adminkim", "testuser", "myadmin", "contest", "latest", "kim01234")) assertNull(PasswordRule.newIdViolation(ok), ok)
    }

    @Test
    fun `로그인 판정(idViolation)에는 걸지 않는다 — 이미 있는 계정은 그대로 쓴다`() {
        assertNull(PasswordRule.idViolation("admin01"))
    }
}
