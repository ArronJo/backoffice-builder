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

    /** [gate] 를 잡았으면 마감을 걸어 돌려준다. 못 잡았으면 null */
    fun take(gate: Semaphore): Held? {
        if (!gate.tryAcquire()) return null
        val held = Held(gate)
        timer.schedule(held::release, SECONDS, TimeUnit.SECONDS)
        return held
    }
}
