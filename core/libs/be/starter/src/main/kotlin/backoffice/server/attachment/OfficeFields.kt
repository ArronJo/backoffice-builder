package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.nio.CharBuffer

/**
 * 필드 코드 검사 — 관계 파일 없이 본문 안에서 다른 프로그램을 부르는 DDE · DDEAUTO 필드를 거절한다 (docs/21. 파일 저장.md §4-6-4).
 * 필드 코드는 여러 조각(`instrText`)으로 나뉘어 적힐 수 있어 필드 경계(`fldChar`)까지 이어 붙여, Word 가 읽는 대로 다시 짠다 (보안 스캔, 2026-12-11 · 2026-12-21).
 * - 필드는 `fldChar` 의 begin · separate · end 로 겹칠 수 있다. 바깥 필드의 이름이 정해지기 전에 안쪽 필드가 오면 거절한다([unknown])
 *   — `QUOTE 68 68 69 65 85 84 79` 처럼 안쪽 필드로 `DDEAUTO` 를 만들어 내는 꼴을 잡는다. `fldSimple` 도 필드 하나로 본다
 * - 필드 요소(`fldChar` · `instrText` · `fldSimple`)는 WordprocessingML 이름공간에서만 받는다. 다른 이름공간의 같은 이름은 거절한다
 * - 아무것도 건너뛰지 않고 한 번에 다 읽는다. WordprocessingML 이 아닌 요소는 Word 가 버리거나(`mc:Ignorable` · 고르지 않은
 *   `mc:AlternateContent` 갈래) 풀어 넣을(`mc:ProcessContent`) 수 있는 구역으로 본다. 구역을 버리든 넣든 필드 코드가 같아야 하므로
 *   구역 안에서는 ① 구역 밖에서 연 필드를 넘기거나(separate) 닫지(end) 못하고 ② 구역 안에서 연 필드는 구역 안에서 닫아야 하며
 *   ③ 바깥 필드가 코드를 읽는 중이면 글자를 둘 수 없다. 구역 안에서 열고 닫는 필드(글상자 속 PAGE 등)는 받는다
 */
internal class OfficeFields : DefaultHandler() {
    /** 모으는 필드 코드 — 필드 종류는 첫 낱말이라 공백을 뺀 앞 몇 글자([all] · [live])를 따로 둔다 */
    private class Buf {
        val text = StringBuilder()

        /** 코드 자리의 모든 글자로 읽은 앞머리와, 지운 글자 · 본문 글자를 뺀 `instrText` 만으로 읽은 앞머리 — 어느 쪽으로 읽어도 걸리게 */
        val all = StringBuilder()
        val live = StringBuilder()

        /** [live] 가 비었을 때 안쪽 필드가 왔다 */
        var orphan = false
    }

    private class Field(
        val simple: Boolean = false,
    ) {
        val code = Buf()
        var inResult = false
    }

    /** 구역에 들어설 때 열려 있던 필드 수와, 그 가운데 코드를 읽는 중인 것이 있었는가 */
    private class Region(
        val depth: Int,
        val outerCode: Boolean,
    )

    private val fields = ArrayDeque<Field>()
    private val regions = ArrayDeque<Region>()

    /** 필드 표시(fldChar) 밖에 놓인 instrText — 필드 경계까지 이어 붙여 필드 코드로 본다 */
    private var loose = Buf()
    private var instr = 0

    /** 지금 요소가 지운 글자(`delInstrText`)가 아닌 `instrText` 인가 */
    private var live = false
    private var text = 0

    override fun resolveEntity(
        publicId: String?,
        systemId: String?,
    ) = InputSource(ByteArrayInputStream(ByteArray(0)))

    override fun startElement(
        uri: String?,
        localName: String,
        qName: String?,
        attributes: Attributes,
    ) {
        if (uri != W) {
            if (localName in FIELD_PARTS) throw unreadable()
            regions.addLast(Region(fields.size, fields.any { !it.inResult }))
            return
        }
        when (localName) {
            "instrText", "delInstrText" -> {
                instr++
                live = localName == "instrText"
            }

            // 글꼴의 글자 번호로 적은 글자 — 무슨 글자인지 알 수 없으므로 안쪽 필드와 같이 본다
            "sym" -> {
                fields.lastOrNull()?.takeIf { !it.inResult }?.let { unknown(it.code) }
            }

            "t", "delText" -> {
                text++
            }

            "fldChar" -> {
                fldChar(attributes.getValue(W, "fldCharType"))
            }

            "fldSimple" -> {
                val field = open(simple = true)
                append(field.code, attributes.getValue(W, "instr").orEmpty(), true)
                field.inResult = true
            }
        }
    }

    override fun endElement(
        uri: String?,
        localName: String,
        qName: String?,
    ) {
        if (uri != W) {
            if (regions.removeLast().depth != fields.size) throw unreadable()
            return
        }
        when (localName) {
            "instrText", "delInstrText" -> if (instr > 0) instr--
            "t", "delText" -> if (text > 0) text--
            "fldSimple" -> if (fields.lastOrNull()?.simple == true) close() else throw unreadable()
        }
    }

    override fun characters(
        ch: CharArray,
        start: Int,
        length: Int,
    ) {
        if (instr == 0 && text == 0) return
        val top = fields.lastOrNull()
        regions.lastOrNull()?.let { if (it.outerCode || (instr > 0 && top == null)) throw unreadable() }
        when {
            top != null -> if (!top.inResult) append(top.code, CharBuffer.wrap(ch, start, length), instr > 0 && live)
            instr > 0 -> append(loose, CharBuffer.wrap(ch, start, length), live)
        }
    }

    override fun endDocument() {
        while (fields.isNotEmpty()) check(fields.removeLast().code)
        check(loose)
    }

    private fun fldChar(type: String?) {
        val region = regions.lastOrNull()
        if (loose.text.isNotEmpty()) {
            // 구역을 버리면 이 경계가 사라져 구역 앞뒤의 instrText 가 하나로 이어진다
            if (region != null) throw unreadable()
            check(loose)
            loose = Buf()
        }
        when (type) {
            "begin" -> {
                open()
            }

            "separate", "end" -> {
                val top = fields.lastOrNull() ?: return
                if (top.simple || (region != null && fields.size <= region.depth)) throw unreadable()
                if (type == "end") close() else top.inResult = true
            }
        }
    }

    private fun open(simple: Boolean = false): Field {
        if (fields.size >= MAX_NESTING) throw unreadable()
        fields.lastOrNull()?.takeIf { !it.inResult }?.let { unknown(it.code) }
        return Field(simple).also(fields::addLast)
    }

    private fun close() = check(fields.removeLast().code)

    /**
     * 필드 코드 안에 값을 알 수 없는 것(안쪽 필드)이 온다 — 파일에 적힌 안쪽 결과는 올린 사람이 아무렇게나 적을 수 있고 Word 는 다시 계산한다.
     * 그래서 결과를 보지 않고, 앞머리가 아직 `DDE` 의 앞부분일 수 있으면(비었거나 `DD` 처럼) 거절한다 (보안 점검 F9, 2026-12-22)
     */
    private fun unknown(code: Buf) {
        if (NAME.startsWith(code.all) || (code.live.isNotEmpty() && NAME.startsWith(code.live))) throw dde()
        if (code.live.isEmpty()) code.orphan = true
    }

    /** 상한까지만 모은다 — 넘으면 앞쪽을 보고 끝 몇 글자만 남긴다. 앞머리는 따로 모아 잘리지 않는다 */
    private fun append(
        to: Buf,
        more: CharSequence,
        live: Boolean,
    ) {
        head(to.all, more)
        if (live) {
            val empty = to.live.isEmpty()
            head(to.live, more)
            if (empty && to.orphan && to.live.isNotEmpty()) throw unreadable()
        }
        to.text.append(more)
        if (to.text.length <= MAX_CODE) return
        check(to)
        val tail = to.text.takeLast(KEEP).toString()
        to.text.setLength(0)
        to.text.append(tail)
    }

    /** 공백 · 제어 · 서식 글자를 뺀 앞머리 — Word 는 조각 앞뒤의 공백을 버리거나 `w:tab` 을 공백으로 넣어, 낱말이 어디서 끊기는지 여기서는 알 수 없다 (보안 점검 F7) */
    private fun head(
        to: StringBuilder,
        more: CharSequence,
    ) {
        var i = 0
        while (to.length < HEAD && i < more.length) {
            val c = more[i++]
            if (!c.isWhitespace() && !c.isISOControl() && c.category != CharCategory.FORMAT) to.append(c.uppercaseChar())
        }
    }

    private fun unreadable() = ApiException.invalid("문서를 읽을 수 없습니다.")

    private fun dde() = ApiException.invalid("다른 프로그램을 실행하는 연결(DDE)이 있는 문서는 올릴 수 없습니다.")

    private fun check(code: Buf) {
        if (code.all.startsWith(NAME) || code.live.startsWith(NAME) || DDE.containsMatchIn(code.text)) throw dde()
    }

    private companion object {
        const val MAX_CODE = 65_536
        const val KEEP = 16
        const val MAX_NESTING = 64
        const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        val FIELD_PARTS = setOf("fldChar", "instrText", "delInstrText", "fldSimple")

        /** 이 이름으로 시작하는 다른 Word 필드는 없다 */
        const val NAME = "DDE"
        const val HEAD = NAME.length
        val DDE = Regex("(?i)(^|[^\\p{L}\\p{N}_])DDE(AUTO)?(\$|[^\\p{L}\\p{N}_])")
    }
}
