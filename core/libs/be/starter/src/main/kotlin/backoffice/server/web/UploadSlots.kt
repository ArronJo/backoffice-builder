package backoffice.server.web

import backoffice.server.attachment.AttachmentLimits
import backoffice.server.attachment.SlotDeadline
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * 업로드 본문을 읽는 자리 — 서버 전체 [AttachmentLimits.MAX_CONCURRENT] 개, 한 계정은 하나까지.
 * 천천히 보내는 한 사람이 서버의 업로드 자리를 모두 잡지 못하게 (보안 스캔, 2026-12-11).
 * 서버 자리는 [SlotDeadline.SECONDS] 가 지나면 먼저 돌려준다 — 계정 몇 개로 모든 자리를 오래 잡지 못하게
 */
internal class UploadSlots {
    private val all = Semaphore(AttachmentLimits.MAX_CONCURRENT)
    private val held = ConcurrentHashMap<String, Int>()

    /** 자리를 잡는다. 이미 이 계정이 쥐고 있거나 서버 자리가 없으면 null */
    fun take(who: String): Held? {
        var mine = false
        held.compute(who) { _, n ->
            val now = n ?: 0
            if (now < 1) {
                mine = true
                now + 1
            } else {
                now
            }
        }
        if (!mine) return null
        val server = SlotDeadline.take(all)
        if (server != null) return Held(who, server)
        release(who)
        return null
    }

    inner class Held(
        private val who: String,
        private val server: SlotDeadline.Held,
    ) {
        fun give() {
            server.release()
            release(who)
        }
    }

    private fun release(who: String) {
        held.computeIfPresent(who) { _, n -> (n - 1).takeIf { it > 0 } }
    }
}
