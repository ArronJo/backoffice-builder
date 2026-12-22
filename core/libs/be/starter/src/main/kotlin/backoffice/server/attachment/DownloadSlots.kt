package backoffice.server.attachment

import backoffice.server.web.BeforeTx
import backoffice.server.web.RequestContext
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * 내려받기 자리 — 서버 전체 [AttachmentLimits.MAX_CONCURRENT] 개, 한 계정은 하나까지. 응답을 다 내보낼 때까지 쥔다 —
 * 처리기가 끝날 때 놓으면 평문(최대 30MB)이 응답 버퍼에 남아 느리게 받는 연결 수만큼 메모리를 잡는다.
 * 자리가 없으면 **온 순서대로** 기다린다 — 계정 몇 개가 자리를 놓자마자 다시 잡아도 먼저 기다린 사람 뒤에 선다 (docs/21. 파일 저장.md §5-3, 사용자 결정 2026-12-22).
 * 기다리는 일은 트랜잭션 전에 한다 — 안에서 기다리면 DB 쓰기 잠금을 쥔다
 */
@Component
class DownloadSlots : BeforeTx {
    private val all = Semaphore(AttachmentLimits.MAX_CONCURRENT, true)

    /** 계정마다의 자리 — 느리게 받는 한 사람이 서버의 자리를 모두 잡지 못하게 (보안 스캔, 2026-12-11) */
    private val accounts = ConcurrentHashMap<String, Semaphore>()

    override fun before(
        ctx: RequestContext,
        admitted: Boolean,
    ) {
        if (admitted && PATHS.containsMatchIn(ctx.path)) hold(ctx, wait = true)
    }

    /** 처리기가 부른다 — 미리 잡아 두지 않은 요청([PATHS] 밖의 업무 API)은 기다리지 않고 잡는다 */
    fun require(ctx: RequestContext) {
        if (!ctx.downloadSlot) hold(ctx, wait = false)
    }

    private fun hold(
        ctx: RequestContext,
        wait: Boolean,
    ) {
        // 기다리는 동안에도 계정 자리를 쥔다 — 서버 줄에는 한 계정이 한 번만 선다
        val mine = accounts.computeIfAbsent(ctx.actor) { Semaphore(1, true) }
        take(mine, wait, MAX_WAITING_PER_ACCOUNT)
        ctx.afterResponse(mine::release)
        take(all, wait, MAX_WAITING)
        ctx.afterResponse(SlotDeadline.limited(all)::release)
        ctx.downloadSlot = true
    }

    /** 줄이 [limit] 만큼 차 있으면 기다리지 않는다 — 기다리는 요청마다 서버 스레드 하나를 쓴다 */
    private fun take(
        gate: Semaphore,
        wait: Boolean,
        limit: Int,
    ) {
        if (wait && gate.queueLength < limit) {
            SlotDeadline.queue(gate)
        } else if (!gate.tryAcquire()) {
            throw AttachmentLimits.busy()
        }
    }

    private companion object {
        val PATHS = Regex("/(attachments?/download|attachment/image|popup/image)$")
        const val MAX_WAITING = 50
        const val MAX_WAITING_PER_ACCOUNT = 2
    }
}
