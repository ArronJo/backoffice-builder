package backoffice.server.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** IP 허용 항목 읽기 (docs/01. 접근 통제.md §1-3) */
class IpRulesTest {
    @Test
    fun `와일드카드는 뒤쪽 칸만 — CIDR 로 바꿔 판정한다`() {
        val r24 = IpRules.screen(" 10.20.30.* ")
        assertEquals("10.20.30.*", r24.entry)
        assertEquals("10.20.30.0/24", r24.cidr)
        assertTrue(r24.matches("10.20.30.255"))
        assertFalse(r24.matches("10.20.31.1"))
        val r16 = IpRules.screen("10.20.*.*")
        assertEquals("10.20.0.0/16", r16.cidr)
        assertTrue(r16.matches("10.20.99.1"))
        assertFalse(r16.matches("10.21.0.1"))
        for (bad in listOf("10.*.*.*", "*.*.*.*", "10.*.30.4", "10.20.*.4", "10.20.30.4*", "fe80::*", "10.20.30.*/24", "300.1.2.*")) {
            assertThrows<IpRules.Invalid>(bad) { IpRules.screen(bad) }
            assertThrows<IllegalStateException>(bad) { IpRules.config(bad) }
        }
    }

    @Test
    fun `화면에 보이는 허용 범위 — 첫 주소 ~ 끝 주소`() {
        assertEquals("10.1.0.0 ~ 10.1.255.255 (65,536개)", IpRules.screen("10.1.*.*").range)
        assertEquals("10.1.2.0 ~ 10.1.2.255 (256개)", IpRules.screen("10.1.2.*").range)
        assertEquals("10.1.2.0 ~ 10.1.2.255 (256개)", IpRules.screen("10.1.2.77/24").range)
        assertEquals("192.168.0.8 ~ 192.168.0.15 (8개)", IpRules.screen("192.168.0.9/29").range)
        assertEquals("10.1.2.3", IpRules.screen("10.1.2.3").range)
        assertEquals("10.1.2.3", IpRules.screen("10.1.2.3/32").range)
        assertEquals("0.0.0.0 ~ 255.255.255.255 (4,294,967,296개)", IpRules.config("0.0.0.0/0").range)
        assertEquals("2001:db8:0:0:0:0:0:0 ~ 2001:db8:0:ffff:ffff:ffff:ffff:ffff (2^80개)", IpRules.screen("2001:db8::/48").range)
    }

    @Test
    fun `IP 하나 · CIDR — IPv4 · IPv6`() {
        assertTrue(IpRules.screen("10.1.2.3").matches("10.1.2.3"))
        assertFalse(IpRules.screen("10.1.2.3").matches("10.1.2.4"))
        assertTrue(IpRules.screen("10.1.2.0/24").matches("10.1.2.200"))
        assertTrue(IpRules.screen("::1").matches("0:0:0:0:0:0:0:1"))
        assertTrue(IpRules.screen("2001:db8::/48").matches("2001:db8:0:ffff::1"))
        for (bad in listOf("", "10.1.2", "10.1.2.256", "010.1.2.3", "10.1.2.3/33", "10.1.2.3/", "10.1.2.3/a", "1.2.3.4/8/8", "fe80::1%eth0", "2001:db8::/129")) {
            assertThrows<IpRules.Invalid>(bad) { IpRules.screen(bad) }
        }
    }

    @Test
    fun `호스트 이름은 받지 않는다 — DNS 를 조회하지 않는다`() {
        for (bad in listOf("localhost", "example.com", "abc", "cafe", "10.0.0.1.nip.io", "host/24")) {
            assertThrows<IpRules.Invalid>(bad) { IpRules.screen(bad) }
            assertThrows<IllegalStateException>(bad) { IpRules.config(bad) }
        }
    }

    @Test
    fun `넓이 제한은 화면 항목에만 — 설정 파일은 그대로 받는다`() {
        assertEquals("10.0.0.0/16", IpRules.screen("10.0.0.0/16").cidr)
        assertThrows<IpRules.Invalid> { IpRules.screen("10.0.0.0/15") }
        assertThrows<IpRules.Invalid> { IpRules.screen("0.0.0.0/0") }
        assertEquals("2001:db8::/48", IpRules.screen("2001:db8::/48").cidr)
        assertThrows<IpRules.Invalid> { IpRules.screen("2001:db8::/47") }
        assertTrue(IpRules.config("10.0.0.0/8").matches("10.200.1.1"))
        assertTrue(IpRules.config("0.0.0.0/0").matches("8.8.8.8"))
        assertTrue(IpRules.config("2001:db8::/32").matches("2001:db8:1::1"))
    }
}
