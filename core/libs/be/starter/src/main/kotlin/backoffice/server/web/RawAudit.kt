package backoffice.server.web

import backoffice.pii.Pii
import backoffice.pii.PiiMasker
import backoffice.pii.PiiType
import backoffice.server.audit.AuditWriter
import backoffice.server.auth.PasswordRule
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.JsonNodeFactory

/**
 * DTO 로 읽기 전에 거절한 요청의 본문을 감사 기록에 남기기 전에 손본다 — 어느 칸이 무엇인지 모르므로 이름으로 가린다.
 * 글자 값의 개인정보 패턴은 뒤에서 [backoffice.pii.PiiJson.redactTree] 가 가린다 (docs/09. 감사 로그/01. 요구사항.md §2-8)
 */
object RawAudit {
    /** 이보다 큰 본문은 내용을 남기지 않는다 — 로그인 없이 보낸 큰 요청이 지울 수 없는 기록을 불리지 못하게 */
    const val MAX_BYTES = 8 * 1024

    /** ID 형식이 아닌 입력을 남길 때 쓰는 값 — ID 칸에 비밀번호를 친 실수가 기록에 남지 않게 (레코드 §1-2-2) */
    const val NOT_AN_ID = "<ID 형식 아님>"

    /** 값이 비밀일 수 있는 칸 이름(소문자) — 화면은 비밀번호를 봉투(sealed)로만 보내지만, 봉투 밖에 실어 보낸 요청도 남기지 않는다 */
    private val SECRET_NAMES = setOf("sealed", "current", "next", "secret", "token", "pin", "otp", "code")

    /**
     * @param pii 처리기가 받는 본문 DTO 의 개인정보 칸(이름 → 종류). 처리기에 가기 전에 거절한 요청(로그인 없음 · 등급 부족 · 중복 요청)도
     *   처리된 요청과 같게 가린다 — 모양(패턴)만 보면 이름처럼 모양이 없는 값이 원문으로 남는다 (요구사항 §2-3)
     */
    fun of(
        raw: ByteArray,
        pii: Map<String, PiiType> = emptyMap(),
    ): JsonNode? {
        if (raw.size > MAX_BYTES) return JsonNodeFactory.instance.objectNode().put("omitted", "본문 ${raw.size}바이트 — 커서 남기지 않음")
        return RawJson.tree(raw)?.let { clean(it, pii) }
    }

    /** 처리기의 `@RequestBody` DTO 와 그 안의 DTO 에서 `@Pii` 칸을 모은다 */
    fun piiFields(handler: org.springframework.web.method.HandlerMethod?): Map<String, PiiType> {
        val body = handler?.methodParameters?.firstOrNull { it.hasParameterAnnotation(org.springframework.web.bind.annotation.RequestBody::class.java) } ?: return emptyMap()
        return cache.computeIfAbsent(body.parameterType) { type -> HashMap<String, PiiType>().also { collect(type, it, 0) } }
    }

    private val cache = java.util.concurrent.ConcurrentHashMap<Class<*>, Map<String, PiiType>>()

    private fun collect(
        type: Class<*>,
        out: MutableMap<String, PiiType>,
        depth: Int,
    ) {
        val plain = type.isPrimitive || type.isEnum || type.name.startsWith("java.") || type.name.startsWith("kotlin.")
        if (depth > MAX_DEPTH || plain) return
        // 봉투로 받는 본문은 봉투 안 칸을 알려 준다 — 옛 형식 · 직접 만든 요청이 그 칸을 봉투 밖에 실어 와도 가린다
        type.getAnnotation(PiiAlso::class.java)?.types?.forEach { collect(it.java, out, depth + 1) }
        for (f in type.declaredFields) {
            f.getAnnotation(Pii::class.java)?.let { out[f.name] = it.value }
            collect(f.type, out, depth + 1)
            // 목록 · 배열 · 맵 안의 DTO 도 본다 — List<Subject> 의 이름 · 회원번호가 원문으로 남지 않게 (보안 스캔, 2026-12-11)
            f.type.componentType?.let { collect(it, out, depth + 1) }
            (f.genericType as? java.lang.reflect.ParameterizedType)
                ?.actualTypeArguments
                ?.mapNotNull { (it as? Class<*>) ?: ((it as? java.lang.reflect.WildcardType)?.upperBounds?.firstOrNull() as? Class<*>) }
                ?.forEach { collect(it, out, depth + 1) }
        }
    }

    private const val MAX_DEPTH = 3

    private fun clean(
        node: JsonNode,
        pii: Map<String, PiiType>,
    ): JsonNode =
        when {
            node.isObject -> {
                val o = JsonNodeFactory.instance.objectNode()
                for ((k, v) in node.properties()) o.set(k, field(k, v, pii))
                o
            }

            node.isArray -> {
                val a = JsonNodeFactory.instance.arrayNode()
                for (v in node) a.add(clean(v, pii))
                a
            }

            else -> {
                node
            }
        }

    private fun field(
        name: String,
        value: JsonNode,
        pii: Map<String, PiiType>,
    ): JsonNode {
        val key = name.lowercase()
        val type = pii[name]
        return when {
            key in SECRET_NAMES || "password" in key || "passwd" in key -> JsonNodeFactory.instance.stringNode(AuditWriter.PASSWORD)
            key == "loginid" && !(value.isString && PasswordRule.idViolation(value.stringValue()) == null) -> JsonNodeFactory.instance.stringNode(NOT_AN_ID)
            type != null && !value.isNull -> JsonNodeFactory.instance.stringNode(if (value.isString) PiiMasker.mask(type, value.stringValue()) else PiiMasker.REPLACEMENT)
            else -> clean(value, pii)
        }
    }
}

/**
 * 받는 본문 클래스에 붙인다 — 봉투 안에 든 칸의 모양을 [types] 로 알려 준다.
 * 처리기에 닿기 전에 거절된 요청은 받은 본문을 그대로 기록하는데(`RawAudit.of`), 가릴 칸은 받는 클래스의 `@Pii` 로만 정한다.
 * 봉투로 받는 클래스에는 그 칸이 없으므로, 같은 이름의 칸을 봉투 밖에 실어 온 요청의 값이 평문으로 남는다 (2026-12-17 검수).
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class PiiAlso(
    vararg val types: kotlin.reflect.KClass<*>,
)
