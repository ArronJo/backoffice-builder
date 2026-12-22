package backoffice.server.attachment

import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 서버 전체 자리(세마포어)를 쥐는 시간의 상한 (보안 스캔 확인, 2026-12-11).
 * 느리게 받거나 보내는 연결은 응답 · 본문이 끝날 때까지 자리를 쥔다 — 계정 몇 개로 서버의 자리를 모두 잡지 못하게 [SECONDS] 가 지나면
 * 서버 자리는 먼저 돌려준다. 계정마다의 자리(한 계정 하나)는 끝날 때까지 쥐므로 한 계정이 메모리를 더 쓰지는 못한다
 */
internal object SlotDeadline {
    const val SECONDS = 30L

    private val timer =
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "slot-deadline").apply { isDaemon = true } }

    /** 한 번만 돌려주는 자리 — [release] 를 여러 번 불러도, 마감이 먼저 돌려줘도 한 번만 반납한다 */
    class Held(
        private val gate: Semaphore,
    ) {
        private val done = AtomicBoolean(false)

        fun release() {
            if (done.compareAndSet(false, true)) gate.release()
        }
    }

    /**
     * 자리가 없으면 차례를 [SECONDS] 까지 기다린다 — 다른 사람이 동시에 올려도 실패하지 않게 (사용자 결정, 2026-12-21).
     * 못 잡으면 503 `UPLOAD_BUSY`. 트랜잭션 밖([Attachments.prepare] · [DownloadSlots])에서만 부른다 — 기다리는 동안 DB 쓰기 잠금을 쥐지 않게 (docs/21. 파일 저장.md §5-13)
     */
    fun queue(gate: Semaphore) {
        val got =
            try {
                gate.tryAcquire(SECONDS, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        if (!got) throw AttachmentLimits.busy()
    }

    /** [gate] 를 잡았으면 마감을 걸어 돌려준다. 못 잡았으면 null */
    fun take(gate: Semaphore): Held? = if (gate.tryAcquire()) limited(gate) else null

    /** 이미 잡은 자리에 마감을 건다 */
    fun limited(gate: Semaphore): Held = Held(gate).also { timer.schedule(it::release, SECONDS, TimeUnit.SECONDS) }
}
