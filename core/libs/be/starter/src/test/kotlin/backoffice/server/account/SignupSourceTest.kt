package backoffice.server.account

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 가입 대기 상한 — IPv6 는 /64 대역째 센다 (보안 스캔 F13, 2026-12-21) */
class SignupSourceTest {
    @Test
    fun `IPv6 는 같은 64 대역의 다른 주소를 한 출처로 센다`() {
        val pending = listOf("2001:db8:1:2::a", "2001:db8:1:2::b", "2001:db8:1:3::a", "10.0.0.1", "10.0.0.2")
        assertEquals(2L, SignupController.sameSource(pending, "2001:db8:1:2::ffff"))
        assertEquals(1L, SignupController.sameSource(pending, "2001:db8:1:3:1::1"))
    }

    @Test
    fun `IPv4 는 주소 하나씩 센다`() {
        val pending = listOf("10.0.0.1", "10.0.0.1", "10.0.0.2")
        assertEquals(2L, SignupController.sameSource(pending, "10.0.0.1"))
        assertEquals(0L, SignupController.sameSource(pending, "10.0.0.3"))
    }
}
