package backoffice.server.attachment

import backoffice.server.audit.AuditWriter
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 첨부 파일 키 정리 (docs/21. 파일 저장.md §3-2 · §3-7) — ① 옛 방식(공용 키로 본문 암호화) 파일을 파일 키 방식으로 바꾸고
 * ② 공용 키를 바꾼 뒤 옛 키로 감싼 파일 키 · 이름을 새 키로 다시 감싼다. 기동할 때와 매일 돈다. 한 일이 있으면 감사 기록 한 줄 (`ATTACHMENT_REKEY`)
 */
@Component
class AttachmentRekey(
    private val attachments: Attachments,
    private val writer: AuditWriter,
    txm: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(AttachmentRekey::class.java)
    private val tx = TransactionTemplate(txm)

    @EventListener(ApplicationReadyEvent::class)
    fun atStartup() = safely()

    @Scheduled(cron = "0 10 5 * * *", zone = "Asia/Seoul")
    fun daily() = safely()

    private fun safely() {
        runCatching { run() }.onFailure { log.error("첨부 파일 키 정리 실패: {}", it.javaClass.simpleName) }
    }

    /** @return 한 일의 건수 — `converted`(파일 키 방식으로 바꾼 파일) · `sha384`(SHA-384 를 채운 줄, 2026-12-17) · `file_key` · `name`(다시 감싼 칸) */
    @Synchronized
    fun run(): Map<String, Int> {
        val counts = linkedMapOf<String, Int>()
        attachments.convertLegacy().takeIf { it > 0 }?.let { counts["converted"] = it }
        attachments.fillSha384().takeIf { it > 0 }?.let { counts["sha384"] = it }
        counts += attachments.rewrap()
        if (counts.isNotEmpty()) {
            log.info("첨부 파일 키 정리 — {}", counts)
            tx.executeWithoutResult { writer.batch("attachment-rekey", "ATTACHMENT_REKEY", counts.mapValues { it.value.toString() }) }
        }
        return counts
    }
}
