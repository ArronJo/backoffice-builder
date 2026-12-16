package backoffice.server.pii

import backoffice.pii.PiiType
import backoffice.server.web.ApiException
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest

/**
 * 파일 다운로드 컴플라이언스 로그 — 다운로드 API 의 감사 로그 한 줄에 `download` 칸으로 담는다 (docs/07. 개인정보 처리.md §3).
 * 사유 · 항목별 형태와 건수(값의 개수) · 파일 형식 · 암호화 여부. 사유가 없으면 내려주지 않는다 (§3-3).
 * 기록을 남기지 못하면 파일을 내려주지 않는다 — 감사 로그와 같은 트랜잭션이다 (§3-4).
 */
object Downloads {
    enum class Form { MASKED, PLAIN }

    data class Item(
        val type: PiiType,
        val form: Form,
        val count: Int,
    )

    fun declare(
        req: HttpServletRequest,
        reason: String?,
        items: List<Item>,
        fileFormat: String,
        encrypted: Boolean,
    ) {
        val ctx = RequestContext.of(req)
        ctx.auditFailedMessage = "기록을 남기지 못해 파일을 내려받을 수 없습니다. 잠시 뒤 다시 시도하세요."
        if (reason == null ||
            !backoffice.server.web.Visible
                .has(reason)
        ) {
            throw ApiException.invalid("다운로드 사유를 입력하세요.")
        }
        ctx.download =
            linkedMapOf(
                "reason" to reason.trim(),
                "items" to items.map { mapOf("type" to it.type.label, "form" to if (it.form == Form.MASKED) "마스킹" else "원문", "count" to it.count.toString()) },
                "fileFormat" to fileFormat,
                "encrypted" to encrypted.toString(),
            )
    }
}
