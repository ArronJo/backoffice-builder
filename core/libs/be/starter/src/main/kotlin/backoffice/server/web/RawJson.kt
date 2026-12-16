package backoffice.server.web

import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.core.ObjectReadContext
import tools.jackson.core.json.JsonFactory
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.JsonNodeFactory

/**
 * 받은 요청 원문을 숫자로 바꾸기 전에 본다 (docs/02. API 규칙.md §1-2).
 * - [hasBareNumber] — 따옴표 없는 숫자가 하나라도 있는가
 * - [tree] — 감사 로그용 나무. 숫자는 받은 글자 그대로 문자열로 (docs/09. 감사 로그/01. 요구사항.md §2-8)
 * 파서는 Jackson 이다 — 직접 만들지 않는다.
 */
object RawJson {
    private val factory = JsonFactory()

    fun hasBareNumber(body: ByteArray): Boolean {
        if (body.isEmpty()) return false
        return runCatching {
            factory.createParser(ObjectReadContext.empty(), body).use { p ->
                var t = p.nextToken()
                while (t != null) {
                    if (t == JsonToken.VALUE_NUMBER_INT || t == JsonToken.VALUE_NUMBER_FLOAT) return@use true
                    t = p.nextToken()
                }
                false
            }
        }.getOrDefault(false)
    }

    /** 읽을 수 없는 본문은 null — 감사 로그에는 빈 요청으로 남긴다 */
    fun tree(body: ByteArray): JsonNode? {
        if (body.isEmpty()) return null
        return runCatching { factory.createParser(ObjectReadContext.empty(), body).use { p -> p.nextToken()?.let { read(p) } } }.getOrNull()
    }

    private fun read(p: JsonParser): JsonNode {
        val f = JsonNodeFactory.instance
        return when (p.currentToken()) {
            JsonToken.START_OBJECT -> {
                val o = f.objectNode()
                while (p.nextToken() == JsonToken.PROPERTY_NAME) {
                    val name = p.currentName()
                    p.nextToken()
                    o.set(name, read(p))
                }
                o
            }

            JsonToken.START_ARRAY -> {
                val a = f.arrayNode()
                while (p.nextToken() != JsonToken.END_ARRAY) a.add(read(p))
                a
            }

            JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> {
                f.stringNode(p.getString())
            }

            JsonToken.VALUE_STRING -> {
                f.stringNode(p.getString())
            }

            JsonToken.VALUE_TRUE -> {
                f.booleanNode(true)
            }

            JsonToken.VALUE_FALSE -> {
                f.booleanNode(false)
            }

            else -> {
                f.nullNode()
            }
        }
    }
}
