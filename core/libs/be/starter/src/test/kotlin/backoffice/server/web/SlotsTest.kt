package backoffice.server.web

import backoffice.server.access.IpPrefix
import backoffice.server.attachment.AttachmentLimits
import backoffice.server.attachment.SlotDeadline
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.Semaphore

/** 보안 스캔(2026-12-11) 조치의 회귀 시험 — 업로드 자리 · 서버 자리 반납 · 주소 묶기 */
class SlotsTest {
    @Test
    fun `업로드 자리 — 한 계정은 하나, 서버 전체는 4개, 돌려주면 다시 잡힌다`() {
        val slots = UploadSlots()
        assertNotNull(slots.take("a"))
        assertNull(slots.take("a"), "같은 계정이 두 번째 자리를 잡았다")
        val others = (1..3).map { slots.take("u$it") }
        others.forEach { assertNotNull(it) }
        assertNull(slots.take("u9"), "서버 자리 ${AttachmentLimits.MAX_CONCURRENT}개를 넘겨 잡혔다")
        others.first()!!.give()
        assertNotNull(slots.take("u9"), "돌려준 자리를 다시 잡지 못했다")
    }

    @Test
    fun `서버 자리 — 마감과 응답 끝에 두 번 반납해도 한 번만 돌아온다`() {
        val gate = Semaphore(1)
        val held = SlotDeadline.take(gate)!!
        assertNull(SlotDeadline.take(gate))
        held.release()
        held.release()
        assertEquals(1, gate.availablePermits(), "자리가 두 번 반납돼 상한보다 늘었다")
    }

    @Test
    fun `주소 묶기 — IPv6 는 64 대역, IPv4 는 그대로, 거절 기록은 IPv4 24 대역`() {
        assertEquals("2001:db8:1:2:0:0:0:0/64", IpPrefix.key("2001:db8:1:2::abcd"))
        assertEquals(IpPrefix.key("2001:db8:1:2::1"), IpPrefix.key("2001:db8:1:2:ffff::9"))
        assertEquals("10.1.1.7", IpPrefix.key("10.1.1.7"))
        assertEquals("192.0.2.0/24", IpPrefix.group("192.0.2.77"))
        assertEquals("not-an-ip", IpPrefix.key("not-an-ip"), "주소가 아닌 값을 이름으로 조회하면 안 된다")
    }
}
