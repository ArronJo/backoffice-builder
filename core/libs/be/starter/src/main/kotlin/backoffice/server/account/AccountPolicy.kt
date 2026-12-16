package backoffice.server.account

import backoffice.server.db.DbTime
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 계정 정책 값 — 비밀번호 변경 주기 · 만료 임박 · 장기 미사용 표시 · 장기 미사용 자동 잠금 (docs/04. 비밀번호.md §3 · docs/06. 사용자 관리.md §2-1).
 * DB(bo_policy_value)가 원본이고 줄이 없으면 [Item.defaultValue]. 서버는 사본을 들고 10초마다 다시 읽는다.
 * 값의 범위 · 서로의 관계는 [check] 한 곳에서 판정한다 — 화면은 안내용 사본만 받는다 (사용자 결정 2026-12-03: 늘리기도 허용 · 상한 고정, 자동 잠금 하한 30일).
 */
@Component
class AccountPolicy(
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(AccountPolicy::class.java)

    enum class Item(
        val key: String,
        val defaultValue: Long,
        val min: Long,
        val max: Long,
    ) {
        /** 비밀번호를 바꾼 뒤 이 일수가 지나면 비밀번호 변경만 쓸 수 있다 */
        PASSWORD_MAX_DAYS("password-max-days", 90, 1, 365),

        /** 만료 이 일수 전부터 만료 임박 — 변경 주기보다 작아야 한다 */
        PASSWORD_WARN_DAYS("password-warn-days", 7, 0, 364),

        /** 이 일수 동안 로그인하지 않으면 배지만 단다 — 자동 잠금보다 작아야 한다 */
        DORMANT_WARN_DAYS("dormant-warn-days", 30, 1, 364),

        /** 이 일수 동안 로그인하지 않으면 배치가 잠근다 — 하한 30일: 모든 계정(primary-owner 포함)에 걸리므로 너무 작으면 화면으로 풀 사람이 없어진다 */
        DORMANT_LOCK_DAYS("dormant-lock-days", 90, 30, 365),
        ;

        companion object {
            fun of(key: String): Item? = entries.firstOrNull { it.key == key }
        }
    }

    data class Value(
        val value: Long,
        val updatedBy: String,
        val updatedAt: String,
    )

    @Volatile
    private var values: Map<Item, Value> = emptyMap()

    init {
        refresh()
    }

    @Scheduled(fixedDelay = REFRESH_MILLIS, initialDelay = REFRESH_MILLIS)
    fun refresh() {
        val read =
            try {
                jdbc
                    .sql("SELECT name, value, updated_by, updated_at FROM bo_policy_value")
                    .query { rs, _ -> Item.of(rs.getString(1))?.let { it to Value(rs.getLong(2), rs.getString(3), rs.getString(4)) } }
                    .list()
                    .filterNotNull()
                    .toMap()
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception,
            ) {
                log.warn("계정 정책(bo_policy_value)을 읽지 못해 마지막으로 읽은 값을 그대로 쓴다 — {}", e.toString())
                return
            }
        val problem = check(Item.entries.associateWith { read[it]?.value ?: it.defaultValue })
        if (problem != null) {
            // DB 를 직접 고쳐 범위 밖 값이 들어간 경우 — 그 값을 쓰지 않는다
            log.warn("!!! 계정 정책(bo_policy_value)이 허용 범위를 벗어나 마지막으로 읽은 값을 그대로 쓴다 — {}", problem)
            return
        }
        values = read
    }

    fun get(i: Item): Long = values[i]?.value ?: i.defaultValue

    fun all(): Map<Item, Value> = Item.entries.associateWith { values[it] ?: Value(it.defaultValue, "system", "") }

    val passwordMaxDays: Long get() = get(Item.PASSWORD_MAX_DAYS)
    val passwordWarnDays: Long get() = get(Item.PASSWORD_WARN_DAYS)
    val dormantWarnDays: Long get() = get(Item.DORMANT_WARN_DAYS)
    val dormantLockDays: Long get() = get(Item.DORMANT_LOCK_DAYS)

    /** 임시 비밀번호이거나 변경 주기가 지났으면 비밀번호 변경만 쓸 수 있다 (docs/03. 로그인.md §2-5 · docs/04. 비밀번호.md §3-3) */
    fun mustChangePassword(a: Account): Boolean = a.status == Account.STATUS_ISSUED || a.passwordAgeDays >= passwordMaxDays

    /** 비밀번호 만료까지 남은 날 */
    fun passwordDaysLeft(a: Account): Long = passwordMaxDays - a.passwordAgeDays

    /** 만료 임박 (docs/04. 비밀번호.md §3-4) */
    fun passwordExpiring(a: Account): Boolean = passwordDaysLeft(a) <= passwordWarnDays

    /** 장기 미사용 자동 잠금 대상인가 — 잠기지 않았고 기준 시각부터 자동 잠금 일수가 지났다. 배치와 로그인이 같은 판정을 쓴다 (docs/06. 사용자 관리.md §2-1) */
    fun dormant(a: Account): Boolean = a.lockedReason == null && a.idleDays >= dormantLockDays

    /** 장기 미사용 표시 날수 — 잠기지 않았고 표시 일수 이상이면 그 날수, 아니면 null */
    fun inactiveDays(a: Account): Long? = a.idleDays.takeIf { a.lockedReason == null && it >= dormantWarnDays }

    /** 판정 — 어긋나면 화면에 보일 문구, 맞으면 null. 저장 · DB 읽기 모두 이것을 거친다 */
    fun check(v: Map<Item, Long>): String? {
        for (i in Item.entries) {
            val n = v[i] ?: return "${label(i)} 값이 없습니다."
            if (n < i.min || n > i.max) return "${label(i)}은(는) ${i.min}일부터 ${i.max}일까지 넣을 수 있습니다."
        }
        if (v.getValue(Item.PASSWORD_WARN_DAYS) >= v.getValue(Item.PASSWORD_MAX_DAYS)) {
            return "${label(Item.PASSWORD_WARN_DAYS)}은(는) ${label(Item.PASSWORD_MAX_DAYS)}보다 작아야 합니다."
        }
        if (v.getValue(Item.DORMANT_WARN_DAYS) >= v.getValue(Item.DORMANT_LOCK_DAYS)) {
            return "${label(Item.DORMANT_WARN_DAYS)}은(는) ${label(Item.DORMANT_LOCK_DAYS)}보다 작아야 합니다."
        }
        return null
    }

    /** 바꾼다 — [check] 를 통과한 값만. 이 서버는 바로, 다른 서버는 10초 안에 */
    fun save(
        v: Map<Item, Long>,
        by: String,
    ) {
        check(v)?.let { throw IllegalArgumentException(it) }
        for ((i, n) in v) {
            jdbc
                .sql(
                    "INSERT INTO bo_policy_value (name, value, updated_by, updated_at) VALUES (?, ?, ?, ${DbTime.NOW}) " +
                        "ON CONFLICT(name) DO UPDATE SET value = excluded.value, updated_by = excluded.updated_by, updated_at = excluded.updated_at",
                ).params(i.key, n, by)
                .update()
        }
        values = values + v.mapValues { (i, n) -> Value(n, by, values[i]?.updatedAt.orEmpty()) }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            refresh()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) = refresh()
            },
        )
    }

    companion object {
        const val REFRESH_MILLIS = 10_000L

        fun label(i: Item): String =
            when (i) {
                Item.PASSWORD_MAX_DAYS -> "비밀번호 변경 주기"
                Item.PASSWORD_WARN_DAYS -> "만료 임박 알림"
                Item.DORMANT_WARN_DAYS -> "장기 미사용 표시"
                Item.DORMANT_LOCK_DAYS -> "장기 미사용 자동 잠금"
            }
    }
}
