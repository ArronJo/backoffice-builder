package backoffice.server.account

import backoffice.server.audit.AuditWriter
import backoffice.server.auth.AdDirectory
import backoffice.server.auth.Envelopes
import backoffice.server.auth.Sessions
import backoffice.server.db.DbTime
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** 당사 HR — 연동 여부(Y · N)는 소스코드에서 정한다: 이 빈을 두면 Y, 없으면 N (docs/06. 사용자 관리.md §2-5) */
interface HrDirectory {
    /** 사번으로 찾은 지금 부서 코드. 사번이 조회되지 않으면(퇴사) null */
    fun deptOf(employeeNo: String): String?
}

/**
 * 계정 · 세션 배치 — 감사 로그 actor `system:<배치 이름>` (docs/09. 감사 로그/01. 요구사항.md §3-3).
 * - 장기 미사용 자동 잠금(기본 90일, AccountPolicy) — 사유 DORMANT, 감사 ACCOUNT_LOCK (docs/06. 사용자 관리.md §2-1)
 * - HR 연동 Y 면 부서 이동 · 퇴사 계정 삭제 (§2-4)
 * - AD 계정 막힘 → 로그인 끊기, 매일 새벽 3시 (docs/03. 로그인.md §4-1)
 * - 만료된 1회용 번호 정리, 10분마다 (§5-7)
 */
@Component
class AccountBatches(
    private val accounts: Accounts,
    private val sessions: Sessions,
    private val envelopes: Envelopes,
    private val writer: AuditWriter,
    private val jdbc: JdbcClient,
    private val hr: ObjectProvider<HrDirectory>,
    private val ad: ObjectProvider<AdDirectory>,
    private val policy: AccountPolicy,
    txm: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(AccountBatches::class.java)
    private val tx = TransactionTemplate(txm)

    @EventListener(ApplicationReadyEvent::class)
    fun announce() {
        if (hr.ifAvailable == null) log.info("HR 연동: N — 부서 이동 · 퇴사 삭제는 사용자관리 메뉴에서 수동으로 한다")
    }

    @Scheduled(cron = "0 0 $DORMANT_LOCK_HOUR * * *", zone = "Asia/Seoul")
    fun dormantLock() {
        val days = policy.dormantLockDays
        for (id in accounts.dormant(days)) {
            tx.executeWithoutResult {
                val before = accounts.find(id) ?: return@executeWithoutResult
                if (accounts.lock(id, Account.LOCK_DORMANT) == 1) {
                    sessions.endFor(id, Sessions.EndReason.LOCKED)
                    writer.batch(
                        AccountLocks.DORMANT_ACTOR,
                        AccountLocks.LOCK,
                        AccountLocks.dormantRequest(before, days),
                        account = accounts.find(id)?.snapshot(),
                    )
                }
            }
        }
    }

    @Scheduled(cron = "0 30 1 * * *", zone = "Asia/Seoul")
    fun hrSync() {
        val directory = hr.ifAvailable ?: return
        val failed = mutableListOf<Throwable>()
        for (a in accounts.all()) {
            // 한 사람을 조회하지 못해도 나머지는 계속한다 — 퇴사한 사람의 계정이 남지 않게
            val dept =
                runCatching { directory.deptOf(a.employeeNo) }.getOrElse {
                    failed += it
                    continue
                }
            // primary-owner 는 전용 부서 코드라 퇴사만 본다 (docs/05. 계정 그룹.md §2-4)
            val moved = a.deptCode != Account.PRIMARY_OWNER_DEPT && dept != null && dept != a.deptCode
            if (dept != null && !moved) continue
            runCatching {
                tx.executeWithoutResult {
                    val reason = if (dept == null) "퇴사" else "부서 이동"
                    accounts.delete(a.loginId)
                    sessions.endFor(a.loginId, Sessions.EndReason.DELETED)
                    writer.batch("account-hr-delete", "ACCOUNT_HR_DELETE", mapOf("loginId" to a.loginId, "reason" to reason), account = a.snapshot())
                }
            }.onFailure { failed += it }
        }
        reportFailed("HR 연동 배치 —", failed)
    }

    /** 조회하거나 지우지 못한 사람은 처리되지 않은 채 남는다 — 건수와 오류 종류만 남긴다(오류 문구에는 사번 등이 들 수 있다) */
    private fun reportFailed(
        what: String,
        failed: List<Throwable>,
    ) {
        if (failed.isNotEmpty()) log.error("{} 실패 {}건 — 그 계정은 처리하지 않았고 다음 배치에서 다시 한다: {}", what, failed.size, failed.map { it.javaClass.simpleName }.distinct())
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Seoul")
    fun adRevoke() {
        val directory = ad.ifAvailable ?: return
        val adSessions =
            jdbc
                .sql("SELECT login_id FROM bo_session WHERE kind = 'AD'")
                .query(String::class.java)
                .list()
                .filterNotNull()
        val failed = mutableListOf<Throwable>()
        for (id in adSessions) {
            val disabled =
                runCatching { directory.isDisabled(id) }.getOrElse {
                    failed += it
                    false
                }
            if (!disabled) continue
            runCatching {
                tx.executeWithoutResult {
                    if (sessions.endFor(id, Sessions.EndReason.AD_DISABLED)) writer.batch("ad-session-revoke", "AD_SESSION_REVOKE", mapOf("loginId" to id))
                }
            }.onFailure { failed += it }
        }
        reportFailed("AD 계정 상태 배치 —", failed)
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 600_000)
    fun purgeNonces() {
        tx.executeWithoutResult {
            val n = envelopes.purgeExpired()
            jdbc.sql("DELETE FROM bo_session_end WHERE ended_at < ${DbTime.minusDays(SESSION_END_DAYS)}").update()
            jdbc.sql("DELETE FROM bo_pii_reveal WHERE expires_at <= ${DbTime.NOW}").update()
            writer.batch("login-nonce-purge", "LOGIN_NONCE_PURGE", mapOf("deleted" to n.toString()))
        }
    }

    companion object {
        /** 장기 미사용 잠금 배치가 도는 시각 (Asia/Seoul, 시) — 시스템 설정 화면의 계정 정책 안내도 이 값을 쓴다. 일수는 AccountPolicy */
        const val DORMANT_LOCK_HOUR = 1
        private const val SESSION_END_DAYS = 7L
    }
}
