package backoffice.server.audit

import backoffice.crypto.Digests
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode

/**
 * 감사 레코드 한 줄의 크기 상한 — 체인 표의 줄은 지울 수 없으므로 **모든** 레코드(로그인한 요청 · 서비스 서버 요청 · 다운로드 사유 등)를
 * [MAX_BYTES] 아래로 묶는다 (docs/09. 감사 로그/01. 요구사항.md §2-8-4, 보안 스캔 2026-12-17 — 전: 로그인한 계정이 1MB 본문으로 1MB 줄을 계속 쌓았다).
 * 상한 아래 레코드는 그대로 둔다. 넘으면 모양(칸 이름 · 짧은 값)은 두고 큰 값만 줄인다 — 번호 · ID 같은 짧은 칸이 남아 누가 무엇을 했는지 잃지 않는다.
 * 줄인 자리에는 원래 길이(개수 · 바이트)와 SHA-384 를 적는다. 개인정보는 이미 가린 뒤의 글자열이다 ([AuditWriter.write]).
 */
object RecordLimit {
    /** 레코드 한 줄(UTF-8)의 상한 */
    const val MAX_BYTES = 16 * 1024

    private const val ALL = Int.MAX_VALUE

    /** 체인 작업기가 읽는 칸 · 행위 — 마지막 단계에서도 통째로 줄이지 않는다 */
    private val HEAD = setOf("action", "actor", "occurredAt", "method", "result")

    private val json = JsonMapper.builder().build()
    private val nodes = JsonNodeFactory.instance

    /** [edge] 의 4배보다 긴 글자는 앞 · 뒤 [edge] 자만, 목록은 앞 [items] 개만, [depth] 깊이부터의 목록 · 객체는 통째로 줄인다 */
    private data class Step(
        val edge: Int,
        val items: Int,
        val depth: Int,
    )

    /** 차례로 더 줄인다 — 처음으로 상한 아래가 되는 단계를 쓴다. 깊이 2 = `request` 같은 칸 안의 목록 · 객체 */
    private val STEPS =
        listOf(
            Step(2048, ALL, ALL),
            Step(512, ALL, ALL),
            Step(128, ALL, ALL),
            Step(128, 100, ALL),
            Step(128, 10, ALL),
            Step(128, 10, 2),
        )

    /** [text] 는 [AuditWriter] 가 만든 레코드 JSON. 상한 아래면 그대로 돌려준다 */
    fun fit(text: String): String {
        if (bytes(text) <= MAX_BYTES) return text
        val root = json.readTree(text)
        var out: JsonNode = root
        for (step in STEPS) {
            out = shrink(root, step, 0)
            val s = json.writeValueAsString(out)
            if (bytes(s) <= MAX_BYTES) return s
        }
        // 그래도 크면 머리 칸 밖의 칸을 큰 것부터 통째로 줄인다 — 칸의 형(object)은 `{"omitted": …}` 로 지킨다.
        // 레코드의 칸 이름은 짧아 줄지 않았으므로 원래 값을 이름으로 찾는다
        val o = out as? ObjectNode ?: return json.writeValueAsString(out)
        val order =
            o
                .properties()
                .map { it.key }
                .filter { it !in HEAD }
                .sortedByDescending { bytes(json.writeValueAsString(o.get(it))) }
        for (k in order) {
            o.set(k, nodes.objectNode().put("omitted", digest(root.get(k))))
            val s = json.writeValueAsString(o)
            if (bytes(s) <= MAX_BYTES) return s
        }
        return json.writeValueAsString(o)
    }

    private fun shrink(
        node: JsonNode,
        step: Step,
        depth: Int,
    ): JsonNode =
        when {
            node.isString -> {
                val s = node.stringValue()
                val t = short(s, step.edge)
                if (t === s) node else nodes.stringNode(t)
            }

            (node.isObject || node.isArray) && depth >= step.depth -> {
                nodes.stringNode(digest(node))
            }

            node.isObject -> {
                val o = nodes.objectNode()
                for ((k, v) in node.properties()) o.set(short(k, step.edge), shrink(v, step, depth + 1))
                o
            }

            node.isArray -> {
                val a = nodes.arrayNode()
                for (i in 0 until minOf(node.size(), step.items)) a.add(shrink(node.get(i), step, depth + 1))
                if (node.size() > step.items) a.add("<줄임: 전체 ${node.size()}개 중 앞 ${step.items}개 · sha384 ${sha384(json.writeValueAsBytes(node))}>")
                a
            }

            else -> {
                node
            }
        }

    /**
     * 긴 글자 — 앞뒤 공백을 뗀 뒤 앞 · 뒤 [edge] 자만 남기고 가운데에 원래 글자 수와 SHA-384 를 적는다.
     * 공백을 먼저 떼는 까닭: 처리기는 공백을 떼고 쓰므로, 양쪽을 공백으로 채운 값의 실제 내용이 가운데로 숨지 않게 한다
     */
    private fun short(
        s: String,
        edge: Int,
    ): String {
        if (s.length <= edge * 4) return s
        val mark = "<줄임: 전체 ${s.codePointCount(0, s.length)}자 · sha384 ${sha384(s.toByteArray(Charsets.UTF_8))}>"
        val core = s.trim()
        if (core.length <= edge * 2) return "$core…$mark"
        // 대리 문자 쌍을 가르지 않는다 — 짝 없는 글자는 UTF-8 로 적을 수 없다 (레코드 §4-13)
        val a = if (core[edge - 1].isHighSurrogate()) edge - 1 else edge
        val b = (core.length - edge).let { if (core[it].isLowSurrogate()) it + 1 else it }
        return core.substring(0, a) + "…" + mark + "…" + core.substring(b)
    }

    private fun digest(node: JsonNode): String {
        val b = json.writeValueAsBytes(node)
        return "<줄임: ${b.size}바이트 · sha384 ${sha384(b)}>"
    }

    private fun sha384(b: ByteArray): String = Digests.sha384(b).toHexString()

    private fun bytes(s: String): Int = s.toByteArray(Charsets.UTF_8).size
}
