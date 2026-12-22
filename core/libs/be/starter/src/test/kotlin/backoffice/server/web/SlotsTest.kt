package backoffice.server.web

import backoffice.server.access.IpPrefix
import backoffice.server.attachment.AttachmentLimits
import backoffice.server.attachment.DownloadSlots
import backoffice.server.attachment.SlotDeadline
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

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
    fun `내려받기 자리 — 온 순서대로 기다리고, 자리를 놓자마자 다시 온 계정은 먼저 기다린 사람 뒤에 선다`() {
        val slots = DownloadSlots()

        fun ctx(who: String) = RequestContext("127.0.0.1", "/api/board/attachment/download", "POST", ByteArray(0)).also { it.actor = who }

        fun ask(who: String) = ctx(who).let { c -> CompletableFuture.supplyAsync { c.also { slots.before(it, true) } }.also { Thread.sleep(100) } }
        val busy = (1..4).map { ctx("slow$it").also { c -> slots.before(c, true) } }
        val victim = ask("victim")
        assertFalse(victim.isDone, "자리가 없는데 잡았다")
        // 자리를 쥔 계정의 다음 요청 — 그 계정의 앞 요청이 끝날 때까지 서버 줄에 서지 못한다
        val again = ask("slow1")
        busy[0].runAfterResponse()
        val got = victim.get(5, TimeUnit.SECONDS)
        assertFalse(again.isDone, "다시 온 계정이 먼저 기다린 사람을 앞질렀다")
        got.runAfterResponse()
        again.get(5, TimeUnit.SECONDS).runAfterResponse()
        // 한 계정이 줄에 세울 수 있는 요청은 둘까지 — 셋째는 바로 거절
        val line = (1..2).map { ask("slow2") }
        assertEquals("UPLOAD_BUSY", (assertThrows<ExecutionException> { ask("slow2").get(5, TimeUnit.SECONDS) }.cause as ApiException).code)
        busy.forEach { it.runAfterResponse() }
        line.forEach { it.get(5, TimeUnit.SECONDS).runAfterResponse() }
        // 권한이 없는 요청 · 다른 API 는 자리를 쓰지 않는다
        assertFalse(ctx("x").also { slots.before(it, false) }.downloadSlot)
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
