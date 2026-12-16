package backoffice.server.notice

import backoffice.server.web.ApiException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/**
 * 공지 본문(에디터 문서 JSON)의 보안 경계 (docs/22. 공지사항.md §4).
 * 받은 값을 고치지 않고 **허용한 노드 · 표시 · 속성만 골라 새로 만든다.** 모르는 것은 거절한다. HTML 을 다루지 않는다.
 */
object RichDoc {
    private val json = JsonMapper.builder().build()
    private val inline = setOf("text", "hardBreak")
    private val block = setOf("paragraph", "heading", "bulletList", "orderedList", "blockquote", "horizontalRule", "image", "table")
    private val children =
        mapOf(
            "doc" to block,
            "paragraph" to inline,
            "heading" to inline,
            "bulletList" to setOf("listItem"),
            "orderedList" to setOf("listItem"),
            "listItem" to block,
            "blockquote" to block,
            "table" to setOf("tableRow"),
            "tableRow" to setOf("tableCell", "tableHeader"),
            "tableCell" to block,
            "tableHeader" to block,
        )
    private val plainMarks = setOf("bold", "italic", "strike")
    private val imageId = Regex("^[0-9a-f]{32}$")
    private val aligns = setOf("left", "center", "right", "justify")
    private val borderColors = setOf("gray", "black", "blue", "red", "green", "orange")
    private val borderWidths = setOf(1, 2, 4)

    /** 내용이 있는 문서인가 — 글자나 이미지 */
    data class Clean(
        val text: String,
        val hasContent: Boolean,
        val imageIds: Set<String>,
    )

    private class Walk(
        val images: Set<String>,
    ) {
        var nodes = 0
        var hasContent = false
        val used = linkedSetOf<String>()
    }

    const val EMPTY = """{"type":"doc","content":[{"type":"paragraph"}]}"""

    /** [images] 는 이 공지에 실제로 붙은 이미지 ID — 다른 파일을 가리키지 못한다 */
    fun clean(
        raw: String,
        images: Set<String>,
    ): Clean {
        if (raw.length > MAX_CHARS) throw bad("내용이 너무 깁니다.")
        val root = runCatching { json.readTree(raw) }.getOrElse { throw bad() }
        if (root?.path("type")?.asString("") != "doc") throw bad()
        val walk = Walk(images)
        val out = node(root, 0, walk)
        return Clean(json.writeValueAsString(out), walk.hasContent, walk.used)
    }

    /** 정리된 문서의 글자만 — 문단마다 줄을 바꾼다. 서비스 응답 · 로그인 화면의 한 줄 안내에 쓴다 */
    fun plain(clean: String): String {
        val lines = mutableListOf<String>()

        fun inline(n: JsonNode): String =
            when (n.path("type").asString("")) {
                "text" -> n.path("text").asString("")
                "hardBreak" -> "\n"
                else -> n.path("content").values().joinToString("") { inline(it) }
            }

        fun walk(n: JsonNode) {
            when (n.path("type").asString("")) {
                "paragraph", "heading" -> lines += inline(n)
                else -> n.path("content").values().forEach { walk(it) }
            }
        }
        walk(json.readTree(clean))
        return lines.joinToString("\n").trim()
    }

    private fun node(
        n: JsonNode,
        depth: Int,
        w: Walk,
    ): ObjectNode {
        if (depth > MAX_DEPTH || ++w.nodes > MAX_NODES) throw bad("내용이 너무 복잡합니다.")
        val type = n.path("type").asString("")
        val out = json.createObjectNode().put("type", type)
        attrs(type, n, out, w)
        val allowed = children[type]
        if (allowed == null) {
            if (n.has("content")) throw bad()
            return out
        }
        val content = n.get("content") ?: return out
        if (!content.isArray) throw bad()
        val list: ArrayNode = out.putArray("content")
        for (c in content.values()) {
            if (c.path("type").asString("") !in allowed) throw bad()
            list.add(node(c, depth + 1, w))
        }
        return out
    }

    private fun attrs(
        type: String,
        n: JsonNode,
        out: ObjectNode,
        w: Walk,
    ) {
        when (type) {
            "text" -> {
                text(n, out, w)
            }

            "image" -> {
                image(n, out, w)
            }

            "heading" -> {
                align(n, out.putObject("attrs").put("level", headingLevel(n)))
            }

            "paragraph" -> {
                align(n, null, out)
            }

            "tableCell", "tableHeader" -> {
                spans(n, out)
                colWidth(n, out)
            }

            "hardBreak", "horizontalRule" -> {
                return
            }

            !in children.keys -> {
                throw bad()
            }
        }
    }

    /** 정렬은 정해진 네 값만. 없으면 칸을 만들지 않는다 */
    private fun align(
        n: JsonNode,
        attrs: ObjectNode?,
        parent: ObjectNode? = null,
    ) {
        val v = n.path("attrs").get("textAlign")
        if (v == null || v.isNull) return
        if (!v.isString || v.asString() !in aligns) throw bad()
        (attrs ?: parent!!.putObject("attrs")).put("textAlign", v.asString())
    }

    /** 병합 칸 수 — 1 은 기본값이라 저장하지 않는다 */
    private fun spans(
        n: JsonNode,
        out: ObjectNode,
    ) {
        for (name in listOf("colspan", "rowspan")) {
            val v = n.path("attrs").get(name)
            if (v == null || v.isNull) continue
            if (!v.isInt || v.asInt() !in 1..MAX_SPAN) throw bad()
            if (v.asInt() > 1) (out.get("attrs") as? ObjectNode ?: out.putObject("attrs")).put(name, v.asInt())
        }
    }

    /** 열 너비(px) — 병합 칸 수만큼의 숫자 배열. 0 은 아직 정하지 않은 열이고, 드래그 값의 소수점은 반올림한다 */
    private fun colWidth(
        n: JsonNode,
        out: ObjectNode,
    ) {
        val v = n.path("attrs").get("colwidth")
        if (v == null || v.isNull) return
        if (!v.isArray || v.size() != n.path("attrs").path("colspan").asInt(1)) throw bad("표 열 너비가 올바르지 않습니다.")
        val widths = v.values().map { px(it) }
        if (widths.all { it == 0 }) return
        val list = (out.get("attrs") as? ObjectNode ?: out.putObject("attrs")).putArray("colwidth")
        widths.forEach { list.add(it) }
    }

    private fun px(v: JsonNode): Int {
        val d = if (v.isNumber) v.asDouble() else Double.NaN
        if (d != 0.0 && d !in MIN_COL_WIDTH.toDouble()..MAX_COL_WIDTH.toDouble()) throw bad("표 열 너비가 올바르지 않습니다.")
        return Math.round(d).toInt()
    }

    private fun text(
        n: JsonNode,
        out: ObjectNode,
        w: Walk,
    ) {
        val t = n.get("text")?.takeIf { it.isString }?.asString() ?: throw bad()
        if (t.isEmpty()) throw bad()
        if (backoffice.server.web.Visible
                .has(t)
        ) {
            w.hasContent = true
        }
        out.put("text", t)
        val marks = n.get("marks") ?: return
        if (!marks.isArray) throw bad()
        val list = out.putArray("marks")
        val seen = HashSet<String>()
        for (m in marks.values()) {
            val type = m.path("type").asString("")
            // 한 글자 안의 같은 표시는 한 번만 — 화면 에디터는 겹친 표시를 만들지 않는다. 겹친 표시는 노드 상한에 세지 않아 문서를 키운다
            if (!seen.add(type)) throw bad()
            val mark = list.addObject().put("type", type)
            when (type) {
                in plainMarks -> Unit
                "link" -> mark.putObject("attrs").put("href", href(m.path("attrs").path("href").asString("")))
                else -> throw bad()
            }
        }
    }

    private fun image(
        n: JsonNode,
        out: ObjectNode,
        w: Walk,
    ) {
        val id = n.path("attrs").path("id").asString("")
        if (!imageId.matches(id) || id !in w.images) throw bad("본문의 이미지를 찾을 수 없습니다.")
        w.used += id
        w.hasContent = true
        val attrs = out.putObject("attrs").put("id", id)
        val width = n.path("attrs").get("width")
        if (width != null && !width.isNull) {
            if (!width.isInt || width.asInt() !in MIN_IMAGE_WIDTH..MAX_IMAGE_WIDTH) throw bad("이미지 크기가 올바르지 않습니다.")
            attrs.put("width", width.asInt())
        }
        align(n, attrs)
        border(n.path("attrs"), attrs)
    }

    /** 테두리는 정해진 색 이름과 두께만, 둘이 함께 있어야 한다. CSS 값을 받지 않는다 */
    private fun border(
        from: JsonNode,
        attrs: ObjectNode,
    ) {
        val color = from.get("borderColor")?.takeUnless { it.isNull }
        val width = from.get("borderWidth")?.takeUnless { it.isNull }
        if (color == null && width == null) return
        val ok = color?.isString == true && color.asString() in borderColors && width?.isInt == true && width.asInt() in borderWidths
        if (!ok) throw bad("이미지 테두리가 올바르지 않습니다.")
        attrs.put("borderColor", color.asString()).put("borderWidth", width.asInt())
    }

    private fun headingLevel(n: JsonNode): Int {
        val level = n.path("attrs").path("level").asInt(0)
        if (level !in 1..MAX_HEADING) throw bad()
        return level
    }

    /** 링크는 https 만 — `javascript:` · `data:` 를 저장하지 않는다 */
    private fun href(raw: String): String {
        val uri = runCatching { java.net.URI(raw) }.getOrElse { throw bad("링크 주소가 올바르지 않습니다.") }
        if (raw.length > MAX_HREF || !uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() || uri.userInfo != null) {
            throw bad("링크는 https 주소만 쓸 수 있습니다.")
        }
        // 서식 글자(쌍방향 제어 U+202E 등) — 주소가 화면에 다르게 보인다 (…/‮gpj.exe 가 …exe.jpg 처럼)
        if (raw.codePoints().anyMatch { Character.getType(it).toByte() == Character.FORMAT }) throw bad("링크 주소가 올바르지 않습니다.")
        return raw
    }

    private fun bad(message: String = "본문 형식이 올바르지 않습니다.") = ApiException.invalid(message)

    private const val MAX_CHARS = 200_000
    private const val MAX_DEPTH = 12
    private const val MAX_NODES = 5_000
    private const val MAX_HREF = 2_000
    private const val MAX_SPAN = 50
    private const val MAX_HEADING = 3
    private const val MIN_COL_WIDTH = 24
    private const val MAX_COL_WIDTH = 2_000
    private const val MIN_IMAGE_WIDTH = 10
    private const val MAX_IMAGE_WIDTH = 100
}
