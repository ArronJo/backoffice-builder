package backoffice.archrules

import com.tngtech.archunit.core.importer.ClassFileImporter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow

class BackofficeRulesTest {
    @Test
    fun `규칙을 어긴 확장 파일을 모두 잡는다`() {
        val classes = ClassFileImporter().importPackages("backoffice.archrules.sample")
        val violated = BackofficeRules.evaluate("backoffice.archrules.sample", classes).map { it.hasViolation() }
        // java.sql · 네이티브 SQL · @Query native · String/Map 응답 · 스레드 · @Async · 암호 API
        assertEquals(listOf(true, false, false, true, true, true, true), violated)
    }

    @Test
    fun `지키는 확장 파일은 통과한다`() {
        val classes = ClassFileImporter().importPackages("backoffice.archrules.clean")
        assertEquals(List(7) { false }, BackofficeRules.evaluate("backoffice.archrules.clean", classes).map { it.hasViolation() })
        // 확장 파일이 하나도 없어도 통과한다
        assertDoesNotThrow { BackofficeRules.check("backoffice.archrules.none") }
    }
}
