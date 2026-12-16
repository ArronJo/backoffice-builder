package backoffice.server.attachment

import java.util.concurrent.ConcurrentHashMap

/** 계정마다 동시에 쥘 수 있는 자리 수 — 서버 전체 자리(4개)를 한 계정이 모두 잡지 못하게 (보안 스캔, 2026-12-11) */
internal object AccountSlots {
    const val PER_ACCOUNT = 1

    /** 자리를 하나 잡는다. 이미 [PER_ACCOUNT] 개면 false */
    fun take(
        held: ConcurrentHashMap<String, Int>,
        who: String,
    ): Boolean {
        var ok = false
        held.compute(who) { _, n ->
            val now = n ?: 0
            if (now < PER_ACCOUNT) {
                ok = true
                now + 1
            } else {
                now
            }
        }
        return ok
    }

    fun give(
        held: ConcurrentHashMap<String, Int>,
        who: String,
    ) {
        held.computeIfPresent(who) { _, n -> (n - 1).takeIf { it > 0 } }
    }
}
