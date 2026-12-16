package backoffice.server.notice

import backoffice.server.web.ApiException
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 정렬 · 표 · 이미지 폭도 허용 목록을 지난다 (docs/22. 공지사항.md §4) */
class RichDocTest {
    private val id = "a".repeat(32)

    private fun doc(inner: String) = """{"type":"doc","content":[$inner]}"""

    private fun cell(
        attrs: String = "",
        type: String = "tableCell",
    ) = """{"type":"$type"${if (attrs.isEmpty()) "" else ""","attrs":{$attrs}"""},"content":[{"type":"paragraph","content":[{"type":"text","text":"칸"}]}]}"""

    private fun table(c: String) = """{"type":"table","content":[{"type":"tableRow","content":[$c]}]}"""

    private fun rejected(raw: String) = assertThrows(ApiException::class.java, { RichDoc.clean(raw, setOf(id)) }, raw)

    @Test
    fun `정렬 · 표 병합 · 이미지 폭은 남기고 모르는 속성은 버린다`() {
        val para = """{"type":"paragraph","attrs":{"textAlign":"center","style":"color:red"},"content":[{"type":"text","text":"글"}]}"""
        val merged = cell(""""colspan":2,"rowspan":3,"colwidth":null,"style":"x","onclick":"evil"""", "tableHeader")
        val image = """{"type":"image","attrs":{"id":"$id","width":40,"textAlign":"right","src":"https://example.invalid/a.png"}}"""
        val out = RichDoc.clean(doc("$para,${table(merged)},$image"), setOf(id)).text
        assertTrue(""""textAlign":"center"""" in out && """"colspan":2""" in out && """"rowspan":3""" in out, out)
        assertTrue(""""width":40""" in out && """"textAlign":"right"""" in out, out)
        listOf("style", "onclick", "colwidth", "src", "example.invalid").forEach { assertFalse(it in out, out) }
    }

    @Test
    fun `기본값은 저장하지 않고, 표의 글자도 뽑는다`() {
        val c = RichDoc.clean(doc(table(cell(""""colspan":1,"rowspan":1,"colwidth":null"""))), emptySet())
        assertFalse("colspan" in c.text, c.text)
        assertTrue(c.hasContent)
        assertTrue(RichDoc.plain(c.text) == "칸")
    }

    @Test
    fun `이미지 테두리는 정해진 색과 두께만 받는다`() {
        val ok = RichDoc.clean(doc("""{"type":"image","attrs":{"id":"$id","borderColor":"red","borderWidth":2}}"""), setOf(id)).text
        assertTrue(""""borderColor":"red"""" in ok && """"borderWidth":2""" in ok, ok)
        listOf(
            """"borderColor":"url(x)","borderWidth":2""",
            """"borderColor":"#ff0000","borderWidth":2""",
            """"borderColor":"red","borderWidth":3""",
            """"borderColor":"red","borderWidth":"2"""",
            """"borderColor":"red"""",
            """"borderWidth":2""",
        ).forEach { rejected(doc("""{"type":"image","attrs":{"id":"$id",$it}}""")) }
    }

    @Test
    fun `표 열 너비는 칸 수만큼의 범위 안 숫자만 받고 소수점은 반올림한다`() {
        val ok = RichDoc.clean(doc(table(cell(""""colspan":2,"colwidth":[120.6,0]"""))), emptySet()).text
        assertTrue(""""colwidth":[121,0]""" in ok, ok)
        val unset = RichDoc.clean(doc(table(cell(""""colwidth":[0]"""))), emptySet()).text
        assertFalse("colwidth" in unset, unset)
        listOf(
            """"colwidth":[100,100]""",
            """"colwidth":[10]""",
            """"colwidth":[2001]""",
            """"colwidth":[-100]""",
            """"colwidth":["100px"]""",
            """"colwidth":[null]""",
            """"colwidth":100""",
            """"colwidth":[1e400]""",
        ).forEach { rejected(doc(table(cell(it)))) }
    }

    @Test
    fun `제목은 1 ~ 3 단계만 받는다`() {
        for (level in 1..3) {
            val raw = doc("""{"type":"heading","attrs":{"level":$level},"content":[{"type":"text","text":"제목"}]}""")
            assertTrue(""""level":$level""" in RichDoc.clean(raw, emptySet()).text)
        }
        listOf(0, 4).forEach { rejected(doc("""{"type":"heading","attrs":{"level":$it},"content":[{"type":"text","text":"제목"}]}""")) }
    }

    @Test
    fun `허용 범위 밖은 거절한다`() {
        rejected(doc("""{"type":"paragraph","attrs":{"textAlign":"url(x)"}}"""))
        rejected(doc("""{"type":"image","attrs":{"id":"$id","width":5}}"""))
        rejected(doc("""{"type":"image","attrs":{"id":"$id","width":101}}"""))
        rejected(doc("""{"type":"image","attrs":{"id":"$id","width":"50%"}}"""))
        rejected(doc(table(cell(""""colspan":0"""))))
        rejected(doc(table(cell(""""rowspan":51"""))))
        rejected(doc(table(cell(""""colspan":"2""""))))
        rejected(doc("""{"type":"tableRow","content":[${cell()}]}"""))
        rejected(doc("""{"type":"table","content":[${cell()}]}"""))
        rejected(doc(table("""{"type":"paragraph"}""")))
    }
}
