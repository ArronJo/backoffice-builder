package backoffice.pii

import tools.jackson.core.JsonGenerator
import tools.jackson.databind.BeanDescription
import tools.jackson.databind.JacksonModule
import tools.jackson.databind.JsonNode
import tools.jackson.databind.SerializationConfig
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.ValueSerializer
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode
import tools.jackson.databind.ser.BeanPropertyWriter
import tools.jackson.databind.ser.ValueSerializerModifier
import tools.jackson.databind.ser.std.StdSerializer

/**
 * `@Pii` 칸을 JSON 으로 바꾸는 길목에서 가린다 — 업무 코드가 부르지 않아도 걸린다 (docs/14. 빌더 구조.md §4-3).
 *
 * - [Mode.RESPONSE] — API 응답. `@Pii` 칸을 종류별로 가린다. 원문 보기 1회 권한으로 [PiiReveal] 이 켜져 있으면 원문 그대로 쓰고 건수를 센다
 *   (docs/07. 개인정보 처리.md §4-1 · §4-7 · §4-13)
 * - [Mode.AUDIT] — 감사 로그. `@Pii` 칸은 늘 가리고, 나머지 문자열은 개인정보 패턴을 찾아 그 부분만 `<개인정보>` 로 바꾼다
 *   (docs/09. 감사 로그/01. 요구사항.md §2-3 · §2-7)
 */
object PiiJson {
    enum class Mode { RESPONSE, AUDIT }

    /** 감사 모드에서 `@Pii` 없는 칸에 개인정보 패턴이 보였을 때 — 칸 이름만 받는다. 값은 넘기지 않는다 (§2-7) */
    fun interface UndeclaredListener {
        fun found(field: String)
    }

    fun module(
        mode: Mode,
        listener: UndeclaredListener = UndeclaredListener { },
    ): JacksonModule {
        val m = SimpleModule("backoffice-pii-$mode")
        m.setSerializerModifier(PiiModifier(mode))
        if (mode == Mode.AUDIT) m.addSerializer(String::class.java, RedactingStringSerializer(listener))
        return m
    }

    /**
     * DTO 로 읽기 전에 거절한 요청(따옴표 없는 숫자 등)의 본문 — 칸의 `@Pii` 를 알 수 없어 모든 글자 값에 패턴 검사를 한다.
     * 숫자는 받은 글자 그대로 문자열로 바꾼다 (docs/09. 감사 로그/01. 요구사항.md §2-8).
     */
    fun redactTree(node: JsonNode): JsonNode =
        when {
            node.isObject -> {
                val o: ObjectNode = JsonNodeFactory.instance.objectNode()
                // 칸 이름도 가린다 — 이름 자리에 개인정보를 넣어 보낸 요청이 그대로 남지 않게
                for ((k, v) in node.properties()) o.set(PiiPatterns.redact(k), redactTree(v))
                o
            }

            node.isArray -> {
                val a: ArrayNode = JsonNodeFactory.instance.arrayNode()
                for (v in node) a.add(redactTree(v))
                a
            }

            node.isString -> {
                JsonNodeFactory.instance.stringNode(PiiPatterns.redact(node.stringValue()))
            }

            node.isNumber -> {
                JsonNodeFactory.instance.stringNode(node.asString())
            }

            else -> {
                node
            }
        }

    private class PiiModifier(
        private val mode: Mode,
    ) : ValueSerializerModifier() {
        override fun changeProperties(
            config: SerializationConfig,
            beanDesc: BeanDescription.Supplier,
            beanProperties: MutableList<BeanPropertyWriter>,
        ): MutableList<BeanPropertyWriter> {
            for (w in beanProperties) {
                val pii = w.getAnnotation(Pii::class.java) ?: continue
                @Suppress("UNCHECKED_CAST")
                w.assignSerializer(PiiValueSerializer(pii.value, mode) as ValueSerializer<Any>)
            }
            return beanProperties
        }
    }

    private class PiiValueSerializer(
        private val type: PiiType,
        private val mode: Mode,
    ) : StdSerializer<Any>(Any::class.java) {
        override fun serialize(
            value: Any,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            if (mode == Mode.RESPONSE && PiiReveal.active()) {
                PiiReveal.count(type, value)
                ctxt.writeValue(gen, value)
                return
            }
            writeMasked(value, gen, ctxt)
        }

        private fun writeMasked(
            value: Any?,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            when {
                value == null -> {
                    gen.writeNull()
                }

                type == PiiType.FREE_FORM || value is Map<*, *> -> {
                    gen.writeString(PiiMasker.REPLACEMENT)
                }

                value is CharSequence -> {
                    gen.writeString(PiiMasker.mask(type, value.toString()))
                }

                value is Iterable<*> -> {
                    gen.writeStartArray()
                    for (e in value) writeElement(e, gen, ctxt)
                    gen.writeEndArray()
                }

                value is Array<*> -> {
                    gen.writeStartArray()
                    for (e in value) writeElement(e, gen, ctxt)
                    gen.writeEndArray()
                }

                else -> {
                    gen.writeString(PiiMasker.mask(type, value.toString()))
                }
            }
        }

        /** 목록의 원소 — 글자 · 숫자는 그 종류로 가리고, DTO 는 안쪽 칸의 `@Pii` 를 따른다 (§2-13 · §2-14) */
        private fun writeElement(
            e: Any?,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            when (e) {
                null -> gen.writeNull()
                is CharSequence, is Number, is Char -> gen.writeString(PiiMasker.mask(type, e.toString()))
                is Iterable<*>, is Array<*>, is Map<*, *> -> writeMasked(e, gen, ctxt)
                else -> ctxt.writeValue(gen, e)
            }
        }
    }

    private class RedactingStringSerializer(
        private val listener: UndeclaredListener,
    ) : StdSerializer<String>(String::class.java) {
        override fun serialize(
            value: String,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            val out = PiiPatterns.redact(value)
            if (out != value) listener.found(gen.streamWriteContext().currentName() ?: "(목록 원소)")
            gen.writeString(out)
        }
    }
}

/**
 * 원문 보기 1회 권한이 확인된 응답 하나를 쓰는 동안만 켜진다 (docs/07. 개인정보 처리.md §4-7).
 * 켜져 있는 동안 응답의 `@Pii` 값 개수를 종류별로 센다 — 노출 항목별 건수 (§4-13).
 */
object PiiReveal {
    private val counts = ThreadLocal<MutableMap<PiiType, Int>?>()

    fun active(): Boolean = counts.get() != null

    fun <T> run(block: () -> T): Pair<T, Map<PiiType, Int>> {
        val c = sortedMapOf<PiiType, Int>()
        counts.set(c)
        try {
            return block() to c.toMap()
        } finally {
            counts.remove()
        }
    }

    internal fun count(
        type: PiiType,
        value: Any,
    ) {
        val c = counts.get() ?: return
        val n =
            when (value) {
                is Iterable<*> -> value.count { it != null }
                is Array<*> -> value.count { it != null }
                else -> 1
            }
        c.merge(type, n, Int::plus)
    }
}
