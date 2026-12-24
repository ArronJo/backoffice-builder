package backoffice.server.audit

import backoffice.audit.AuditChainHasher
import backoffice.pii.PiiJson
import backoffice.server.db.DbTime
import backoffice.server.web.Sealed
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.JsonNode
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.ser.std.StdSerializer
import tools.jackson.module.kotlin.KotlinModule
import java.time.Instant

/**
 * 감사 레코드를 대기 표(`bo_audit_outbox`)에 넣는다 — 체인 표에는 체인 작업기만 쓴다 (docs/09. 감사 로그/01. 요구사항.md §1-8 · §4-2).
 * 레코드 문자열은 여기서 한 번만 만든다 (Jackson, 02. 레코드.md §4-11). 개인정보는 마스킹, 비밀번호 봉투는 `<비밀번호>` 로 바꾼다.
 * 대기 표에 넣을 때 그 줄 하나의 HMAC(`rowMac`)을 함께 넣는다 (§4-13).
 */
@Component
class AuditWriter(
    private val jdbc: JdbcClient,
    private val hasher: AuditChainHasher,
) {
    private val log = LoggerFactory.getLogger(AuditWriter::class.java)
    private val currentAction = ThreadLocal<String>()

    private val mapper: JsonMapper =
        JsonMapper
            .builder()
            .addModule(KotlinModule.Builder().build())
            .addModule(
                PiiJson.module(PiiJson.Mode.AUDIT) { field ->
                    // 값은 적지 않는다 — API 명과 칸 이름만 (docs/09. 감사 로그/01. 요구사항.md §2-7)
                    log.warn("개인정보 선언 누락 의심 — API={} 칸={}", currentAction.get(), field)
                },
            ).addModule(
                SimpleModule("backoffice-sealed")
                    .addSerializer(Sealed::class.java, SealedSerializer())
                    .addSerializer(Verbatim::class.java, VerbatimSerializer()),
            ).build()

    /**
     * 개인정보가 아님이 확실한 값 — 해시 · 순번처럼 시스템이 만든 값. 개인정보 패턴 검사를 건너뛰고 그대로 남긴다.
     * 예외는 첨부 파일 이름 하나다 — 개인정보가 들 수 있지만 원문으로 남기기로 정했다 (§2-7-1).
     * 64자 hex 해시는 약 1.8% 확률로 숫자 덩어리가 전화번호 · 카드번호 패턴에 걸려 가려진다 — 그러면 체인을 잇는 값이 사라진다
     */
    data class Verbatim(
        val value: String,
    )

    private class VerbatimSerializer : StdSerializer<Verbatim>(Verbatim::class.java) {
        override fun serialize(
            value: Verbatim,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            gen.writeString(value.value)
        }
    }

    /** 비밀번호 봉투는 내용과 길이를 남기지 않는다 (docs/09. 감사 로그/01. 요구사항.md §2-4 · §2-5) */
    private class SealedSerializer : StdSerializer<Sealed>(Sealed::class.java) {
        override fun serialize(
            value: Sealed,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            gen.writeString(PASSWORD)
        }
    }

    /**
     * 레코드 한 줄. 필드 순서: action · actor · occurredAt · method · request · result · (account · download · piiView · client)
     * [client] 는 접속 IP · 브라우저 · OS (docs/09. 감사 로그/02. 레코드.md §1-13). 배치는 없다
     * [request] 가 DTO 면 `@Pii` 를 따르고, [JsonNode] 면(DTO 로 읽기 전에 거절한 요청) 모든 글자에 패턴 검사를 한다.
     */
    fun record(
        action: String,
        actor: String,
        method: String,
        request: Any?,
        result: String,
        extra: Extra = Extra(),
        occurredAt: Instant = Instant.now(),
    ): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["action"] = action
        m["actor"] = actor
        m["occurredAt"] = DbTime.format(occurredAt)
        m["method"] = method
        m["request"] =
            when (request) {
                null -> emptyMap<String, Any>()
                is JsonNode -> maskSealed(PiiJson.redactTree(request))
                else -> request
            }
        m["result"] = result
        if (extra.account != null) m["account"] = extra.account
        if (extra.download != null) m["download"] = extra.download
        if (extra.piiView != null) m["piiView"] = extra.piiView
        if (extra.client != null) m["client"] = extra.client
        return m
    }

    /**
     * 짝 없는 대리 문자는 U+FFFD 로 바꿔 남긴다 — 요청이 보낸 그런 글자(`"\ud800"`) 하나로 기록을 못 만들어 요청이 500 이 되지 않게.
     * 체인의 해시는 바꾼 뒤의 글자열로 만든다(바꾸기 전 글자열은 UTF-8 로 적을 수 없다 — 요구사항 §4-13)
     */
    private fun wellFormed(text: String): String {
        var bad = false
        for (i in text.indices) {
            val c = text[i]
            if (c.isHighSurrogate() && !(i + 1 < text.length && text[i + 1].isLowSurrogate())) bad = true
            if (c.isLowSurrogate() && !(i > 0 && text[i - 1].isHighSurrogate())) bad = true
            if (bad) break
        }
        if (!bad) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                    out.append(c).append(text[i + 1])
                    i++
                }

                c.isSurrogate() -> {
                    out.append('\uFFFD')
                }

                else -> {
                    out.append(c)
                }
            }
            i++
        }
        return out.toString()
    }

    /**
     * 로그인 없이 보낸 요청의 본문 — 지울 수 없는 체인에 남으므로 크기를 묶는다 (보안 스캔, 2026-12-11).
     * [contentless] 면(로그인 없음 · 끊긴 세션으로 거절) 내용 없이 크기와 해시만, 아니면 [maxBytes] 를 넘을 때 내용을 빼고 크기만 남긴다
     */
    fun bounded(
        request: Any?,
        maxBytes: Int,
        contentless: Boolean,
    ): Any? {
        if (request == null) return null
        val bytes = runCatching { mapper.writeValueAsBytes(request) }.getOrNull() ?: return mapOf("omitted" to "본문을 적을 수 없음")
        if (contentless) {
            return linkedMapOf(
                "size" to bytes.size.toString(),
                "sha384" to
                    Verbatim(
                        backoffice.crypto.Digests
                            .sha384(bytes)
                            .toHexString(),
                    ),
            )
        }
        if (bytes.size <= maxBytes) return request
        return mapOf("omitted" to "본문 ${bytes.size}바이트 — 커서 남기지 않음")
    }

    /**
     * 대기 표에 넣는다. 지금 트랜잭션에 함께 묶인다 — 실패하면 예외 (fail-closed, §4-1).
     * 한 줄의 크기는 [RecordLimit] 이 묶는다 — 요청 본문 · 다운로드 사유 등 모든 칸, 모든 호출자 (요구사항 §2-8-4)
     */
    fun write(record: Map<String, Any?>) {
        currentAction.set(record["action"] as String?)
        val text =
            try {
                RecordLimit.fit(wellFormed(mapper.writeValueAsString(record)))
            } finally {
                currentAction.remove()
            }
        jdbc
            .sql("INSERT INTO bo_audit_outbox (record, row_mac, kid, created_at) VALUES (?, ?, ?, ${DbTime.NOW})")
            .params(text, hasher.rowMac(text), hasher.activeKid)
            .update()
    }

    /** 배치 기록 — actor `system:<배치 이름>`, method `BATCH` (docs/09. 감사 로그/02. 레코드.md §1-2 · §1-7) */
    fun batch(
        name: String,
        action: String,
        request: Any?,
        result: String = "SUCCESS",
        account: Any? = null,
    ) = write(record(action, "system:$name", "BATCH", request, result, Extra(account = account)))

    /** 레코드의 선택 필드 — 계정 · 다운로드 · 원문 조회 · 접속 정보 (docs/09. 감사 로그/02. 레코드.md §1-10 ~ §1-13) */
    data class Extra(
        val account: Any? = null,
        val download: Any? = null,
        val piiView: Any? = null,
        val client: Map<String, String?>? = null,
    )

    companion object {
        const val PASSWORD = "<비밀번호>"

        /**
         * DTO 로 읽기 전에 거절한 요청(형식 오류 · 중복 등)의 본문에서 비밀번호 봉투 `sealed` 를 [PASSWORD] 로 바꾼다.
         * 비밀번호는 모두 봉투로만 오므로(docs/03. 로그인.md §5-14-1) 봉투 칸을 바꾸면 비밀번호 행위가 모두 덮인다.
         * 봉투 암호문은 서버 비밀키로 열리므로 내용도 길이도 남기지 않는다 (docs/09. 감사 로그/01. 요구사항.md §2-4 · §2-5)
         */
        fun maskSealed(node: JsonNode): JsonNode =
            when {
                node.isObject -> {
                    val o = JsonNodeFactory.instance.objectNode()
                    for ((k, v) in node.properties()) o.set(k, if (k == "sealed") JsonNodeFactory.instance.stringNode(PASSWORD) else maskSealed(v))
                    o
                }

                node.isArray -> {
                    val a = JsonNodeFactory.instance.arrayNode()
                    for (v in node) a.add(maskSealed(v))
                    a
                }

                else -> {
                    node
                }
            }
    }
}
