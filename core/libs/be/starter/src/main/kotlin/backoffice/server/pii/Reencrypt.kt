package backoffice.server.pii

import backoffice.crypto.AesGcmCipher
import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.audit.AuditWriter
import jakarta.persistence.Column
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.Table
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * AES 키를 바꾼 뒤 옛 키 ID 가 붙은 값을 새 키로 다시 암호화한다 (docs/10. 암호화/02. 개인키 암호.md §3-4).
 * 도중에 멈춰도 값마다 키 ID 가 있어 섞여 있어도 풀리고, 다시 돌리면 남은 것부터 한다. 돈 날마다 한 줄 (`PII_REENCRYPT`).
 * 대상 칸은 엔티티의 `@Pii` 칸(JPA 메타모델)과 AD 이름(`bo_session.name_enc`)이다.
 */
@Component
class Reencrypt(
    private val jdbc: JdbcClient,
    private val emf: EntityManagerFactory,
    private val cipher: AesGcmCipher,
    private val writer: AuditWriter,
    txm: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(Reencrypt::class.java)
    private val tx = TransactionTemplate(txm)

    data class Target(
        val table: String,
        val column: String,
        val type: PiiType,
    )

    fun targets(): List<Target> {
        val list = mutableListOf(Target("bo_session", "name_enc", PiiType.NAME_KO))
        for (e in emf.metamodel.entities) {
            val c = e.javaType
            val table = c.getAnnotation(Table::class.java)?.name ?: continue
            for (f in c.declaredFields) {
                val pii = f.getAnnotation(Pii::class.java) ?: continue
                val col = f.getAnnotation(Column::class.java)?.name?.takeIf(String::isNotEmpty) ?: f.name
                list += Target(table, col, pii.value)
            }
        }
        return list
    }

    @Scheduled(cron = "0 0 5 * * *", zone = "Asia/Seoul")
    fun daily() {
        runCatching { run() }.onFailure { log.error("재암호화 배치 실행 실패: {}", it.javaClass.simpleName) }
    }

    /** @return 칸마다 다시 암호화한 건수 */
    fun run(): Map<String, Int> {
        val active = "%04X".format(cipher.activeKid)
        val counts = linkedMapOf<String, Int>()
        for (t in targets()) {
            val rows =
                jdbc
                    .sql("SELECT rowid, ${t.column} FROM ${t.table} WHERE ${t.column} IS NOT NULL AND hex(substr(${t.column}, 1, 2)) <> ?")
                    .param(active)
                    .query { rs, _ -> rs.getLong(1) to rs.getBytes(2) }
                    .list()
            if (rows.isEmpty()) continue
            for (chunk in rows.chunked(CHUNK)) {
                tx.executeWithoutResult {
                    for ((rowid, stored) in chunk) {
                        val plain = cipher.decrypt(t.type.name, stored)
                        jdbc.sql("UPDATE ${t.table} SET ${t.column} = ? WHERE rowid = ?").params(cipher.encrypt(t.type.name, plain), rowid).update()
                    }
                }
            }
            counts["${t.table}.${t.column}"] = rows.size
        }
        if (counts.isNotEmpty()) {
            tx.executeWithoutResult { writer.batch("pii-reencrypt", "PII_REENCRYPT", counts.mapValues { it.value.toString() }) }
        }
        return counts
    }

    companion object {
        private const val CHUNK = 500
    }
}
