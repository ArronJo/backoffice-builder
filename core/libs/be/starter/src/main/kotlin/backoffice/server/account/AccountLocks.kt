package backoffice.server.account

import backoffice.server.audit.AuditWriter
import backoffice.server.web.RequestContext

/**
 * 계정 잠금 감사 기록 — 사유와 상관없이 행위 코드 `ACCOUNT_LOCK`, 해제는 `ACCOUNT_UNLOCK` (docs/09. 감사 로그/02. 레코드.md §2-26 · §2-27).
 * 사유는 `request.reason` 과 `account.lockedReason` 에 같은 값 — [Account.LOCK_FAILED] · [Account.LOCK_DORMANT] · [Account.LOCK_ADMIN].
 */
object AccountLocks {
    const val LOCK = "ACCOUNT_LOCK"
    const val UNLOCK = "ACCOUNT_UNLOCK"

    /**
     * 연속 실패로 잠긴 순간 — 실패 기록과 같은 트랜잭션에 한 줄 더 남긴다. `trigger` 는 잠그게 한 요청의 행위 코드.
     * backoffice 에 없는 ID(AD 로 본 ID)는 계정 행이 없어 [account] 가 null 이다.
     */
    fun failed(
        writer: AuditWriter,
        ctx: RequestContext,
        loginId: String,
        account: Any?,
    ) {
        ctx.extraRecords +=
            writer.record(
                LOCK,
                ctx.actor,
                ctx.method,
                linkedMapOf("loginId" to loginId, "reason" to Account.LOCK_FAILED, "failures" to Account.MAX_FAILURES.toString(), "trigger" to ctx.action),
                "SUCCESS",
                AuditWriter.Extra(account = account, client = ctx.client()),
            )
    }

    /** 장기 미사용 자동 잠금 행위자 — 배치와 로그인 판정이 같은 이름을 쓴다. 감사 로그 actor `system:<이름>` */
    const val DORMANT_ACTOR = "account-dormant-lock"

    /** 장기 미사용 자동 잠금의 요청 칸 — 누구를 · 왜 · 기준 시각 · 일수 (docs/09. 감사 로그/02. 레코드.md §2-26) */
    fun dormantRequest(
        a: Account,
        days: Long,
    ): Map<String, String> = linkedMapOf("loginId" to a.loginId, "reason" to Account.LOCK_DORMANT, "since" to a.idleSince, "days" to days.toString())

    /**
     * 로그인 시도에서 장기 미사용을 잠근 순간 — 비밀번호를 확인하기 전이다. 행위자는 시스템(배치와 같은 이름),
     * 로그인 실패 기록과 같은 트랜잭션에 남긴다. `trigger` 는 잠그게 한 요청의 행위 코드.
     */
    fun dormantAtLogin(
        writer: AuditWriter,
        ctx: RequestContext,
        a: Account,
        days: Long,
        account: Any?,
    ) {
        ctx.extraRecords +=
            writer.record(
                LOCK,
                "system:$DORMANT_ACTOR",
                ctx.method,
                dormantRequest(a, days) + ("trigger" to ctx.action),
                "SUCCESS",
                AuditWriter.Extra(account = account, client = ctx.client()),
            )
    }
}
