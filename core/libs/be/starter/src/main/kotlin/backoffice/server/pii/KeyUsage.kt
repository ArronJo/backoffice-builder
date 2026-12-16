package backoffice.server.pii

import backoffice.crypto.AesGcmCipher
import backoffice.server.audit.Alerts
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * AES 키 하나로 암호화한 횟수 — 2³² 상한 (docs/10. 암호화/02. 개인키 암호.md §2-4 · §2-4-1).
 * 암호화한 업무 트랜잭션과 함께 `bo_key_usage` 를 올린다 — 되돌려진 트랜잭션의 암호화는 횟수에서도 빠진다.
 * 90% 에서 경보, 상한에 닿으면 그 키로는 더 암호화하지 않고 저장을 오류로 거절한다.
 */
@Component
class KeyUsage(
    private val jdbc: JdbcClient,
    private val alerts: Alerts,
) : AesGcmCipher.UsageCounter {
    class LimitReachedException(
        kid: Int,
    ) : IllegalStateException("AES 키 $kid 의 암호화 횟수가 상한(2^32)에 닿았다 — 키를 바꿔야 한다")

    private val pendingKey = Any()

    override fun beforeEncrypt(kid: Int) {
        val used =
            jdbc
                .sql("SELECT count FROM bo_key_usage WHERE kid = ?")
                .param(kid)
                .query(Long::class.java)
                .optional()
                .orElse(0L)
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            check(used + 1, kid)
            add(kid, 1)
            return
        }
        @Suppress("UNCHECKED_CAST")
        val pending =
            TransactionSynchronizationManager.getResource(pendingKey) as MutableMap<Int, Long>?
                ?: mutableMapOf<Int, Long>().also { map ->
                    TransactionSynchronizationManager.bindResource(pendingKey, map)
                    TransactionSynchronizationManager.registerSynchronization(
                        object : TransactionSynchronization {
                            override fun beforeCommit(readOnly: Boolean) {
                                for ((k, n) in map) add(k, n)
                            }

                            override fun afterCompletion(status: Int) {
                                TransactionSynchronizationManager.unbindResourceIfPossible(pendingKey)
                            }
                        },
                    )
                }
        val next = pending.getOrDefault(kid, 0L) + 1
        check(used + next, kid)
        pending[kid] = next
    }

    private fun check(
        total: Long,
        kid: Int,
    ) {
        if (total > LIMIT) throw LimitReachedException(kid)
        if (total >= WARN) alerts.raise(Alerts.Code.AES_KEY_USAGE_HIGH, "AES 키 사용 횟수가 상한의 90% 를 넘었다 — 키 ID=$kid 횟수=$total")
    }

    private fun add(
        kid: Int,
        n: Long,
    ) {
        jdbc
            .sql("INSERT INTO bo_key_usage (kid, count) VALUES (?, ?) ON CONFLICT(kid) DO UPDATE SET count = count + excluded.count")
            .params(kid, n)
            .update()
    }

    companion object {
        const val LIMIT = 1L shl 32
        const val WARN = LIMIT / 10 * 9
    }
}
