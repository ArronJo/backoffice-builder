package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** docx 필드 검사 — 호환 표기(mc:*)로 건너뛰게 하는 우회와, 글상자 속 필드가 든 보통 문서 (docs/21. 파일 저장.md §4-6-4) */
class DocxFieldScanTest {
    private val inspector = AttachmentInspector()

    private fun docx(
        body: String,
        root: String = "w:document",
        rootAttrs: String = "",
        decl: String = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
    ): ByteArray {
        val ct = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
        val ns =
            listOf("w" to W, "mc" to MC, "w14" to W14, "wps" to WPS, "wp" to WP, "a" to A, "v" to V)
                .joinToString(" ") { (p, u) -> "xmlns:$p=\"$u\"" }
        val types =
            """<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
                """<Override PartName="/word/document.xml" ContentType="$ct"/></Types>"""
        val doc = """$decl<$root $ns $rootAttrs><w:body>$body</w:body></$root>"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((n, s) in listOf("[Content_Types].xml" to types, "word/document.xml" to doc)) {
                z.putNextEntry(ZipEntry(n))
                z.write(s.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun rejected(raw: ByteArray) = assertThrows<ApiException> { inspector.inspect("a.docx", raw, UploadType.entries.toSet()) }

    private fun accepted(raw: ByteArray) = assertDoesNotThrow { inspector.inspect("a.docx", raw, UploadType.entries.toSet()) }

    private fun fc(type: String) = """<w:r><w:fldChar w:fldCharType="$type"/></w:r>"""

    private fun ins(code: String) = """<w:r><w:instrText xml:space="preserve">$code</w:instrText></w:r>"""

    private fun t(s: String) = "<w:r><w:t>$s</w:t></w:r>"

    private fun field(
        code: String,
        result: String = t("1"),
    ) = fc("begin") + ins(code) + fc("separate") + result + fc("end")

    private fun p(vararg runs: String) = "<w:p>${runs.joinToString("")}</w:p>"

    private fun choice(
        c: String,
        f: String,
    ) = """<mc:AlternateContent><mc:Choice Requires="w14">$c</mc:Choice><mc:Fallback>$f</mc:Fallback></mc:AlternateContent>"""

    /** Word 가 실제로 쓰는 글상자 — Choice 는 wps 글상자, Fallback 은 VML 글상자. 둘 다 같은 문단을 품는다 */
    private fun textBox(inner: String): String {
        val wps = "<w:drawing><wp:anchor><a:graphic><a:graphicData><wps:wsp><wps:txbx><w:txbxContent>$inner</w:txbxContent></wps:txbx>"
        val vml = "<w:pict><v:shape><v:textbox><w:txbxContent>$inner</w:txbxContent></v:textbox></v:shape></w:pict>"
        return "<w:r>" + choice("$wps</wps:wsp></a:graphicData></a:graphic></wp:anchor></w:drawing>", vml) + "</w:r>"
    }

    @Test
    fun `mc Ignorable 로 본문 이름공간을 버리라고 적어도 DDE 필드를 거절한다`() {
        rejected(docx(p(field("DDEAUTO c:\\a.exe")), rootAttrs = "mc:Ignorable=\"w\""))
        rejected(docx(p(field("DDEAUTO c:\\a.exe")), rootAttrs = "mc:Ignorable=\"w14\tw\""))
    }

    @Test
    fun `ProcessContent 로 풀어 넣는 감싸개 안에서 바깥 필드 코드를 잇지 못한다`() {
        val attrs = "xmlns:x=\"urn:x\" mc:Ignorable=\"x\" mc:ProcessContent=\"x:wrap\""
        rejected(docx(p(fc("begin"), ins("DD"), "<x:wrap>", ins("EAUTO c:\\a.exe"), "</x:wrap>", fc("end")), rootAttrs = attrs))
        rejected(docx(p(fc("begin"), ins("INCLUDE"), "<x:wrap>${t("TEXT x.docx")}</x:wrap>", fc("end")), rootAttrs = attrs))
        rejected(docx(p("<x:wrap>", field("DDEAUTO c:\\a.exe"), "</x:wrap>"), rootAttrs = attrs))
    }

    @Test
    fun `AlternateContent 의 어느 갈래를 Word 가 골라도 위험한 필드는 거절한다`() {
        rejected(docx(p(fc("begin"), choice(ins("DDEAUTO c:\\a.exe"), ins("PAGE")), fc("separate"), fc("end"))))
        rejected(docx(p(fc("begin"), ins("DDE"), choice(fc("end"), ""), ins("AUTO c:\\a.exe"), fc("end"))))
        rejected(docx(p(choice(fc("begin") + ins("DDEAUTO c:\\a.exe"), fc("begin") + ins("PAGE")), fc("separate"), fc("end"))))
        rejected(docx(p(fc("begin"), ins("PAGE"), choice(fc("separate"), ""), t("x"), fc("end"))))
    }

    @Test
    fun `접두어를 다른 이름공간에 다시 묶은 필드 요소와 Strict 이름공간의 필드 요소를 거절한다`() {
        val strict = "http://purl.oclc.org/ooxml/wordprocessingml/main"
        rejected(docx(p("<w:r xmlns:w=\"$strict\" mc:Ignorable=\"w\"><w:fldChar w:fldCharType=\"begin\"/></w:r>")))
        rejected(docx(p("<s:fldSimple xmlns:s=\"$strict\" s:instr=\"DDEAUTO c:\\a.exe\"/>")))
    }

    @Test
    fun `글자가 아닌 Latin-1 바이트로 읽히는 루트 접두어도 XML 로 보고 검사한다`() {
        val body = p(field("DDEAUTO c:\\a.exe")).replace("w:", "א:")
        rejected(docx(body, root = "א:document", rootAttrs = "xmlns:א=\"$W\"", decl = ""))
    }

    @Test
    fun `상한보다 긴 필드 코드도 첫 낱말의 연결 필드를 거절한다`() {
        rejected(docx(p(field("INCLUDEPICTURE \"http://evil.example/a.png\" " + "a".repeat(70_000)))))
        rejected(docx(p(fc("begin"), ins("DD" + "a".repeat(70_000) + " DDEAUTO c:\\a.exe"), fc("end"))))
    }

    @Test
    fun `공백뿐인 바깥 코드에 이어지는 안쪽 결과는 첫 낱말로 보고, 글자가 있는 바깥 코드 뒤의 결과는 첫 낱말로 보지 않는다`() {
        val link = "INCLUDEPICTURE \"http://evil.example/a.png\" " + "a".repeat(70_000)

        fun nested(outer: String) = p(fc("begin"), ins(outer), field(" QUOTE x ", t(link)), fc("separate"), fc("end"))
        rejected(docx(nested(" \t ")))
        accepted(docx(nested(" QUOTE ")))
    }

    @Test
    fun `공백뿐인 바깥 코드 아래 결과 글자가 많아도 바깥 코드를 글자마다 다시 훑지 않는다`() {
        // 글자를 섞어 눌림 비율 상한 아래로 둔다 — 전: 결과 글자(w:t) 하나마다 공백 65,000자 코드를 처음부터 다시 훑었다 (보안 점검 F6)
        val rnd = Random(1)
        val many = StringBuilder().apply { repeat(400_000) { append("<w:t>").append('a' + rnd.nextInt(26)).append("</w:t>") } }
        val raw = docx(p(fc("begin"), ins(" QUOTE " + " ".repeat(65_000)), fc("begin"), ins(" QUOTE x "), fc("separate"), many.toString(), fc("end"), fc("separate"), fc("end")))
        val t = System.nanoTime()
        accepted(raw)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue(ms < 5000, "${ms}ms")
    }

    @Test
    fun `코드 자리의 w t 와 fldSimple 결과도 바깥 필드의 코드로 본다`() {
        rejected(docx(p(fc("begin"), t("DDEAUTO c:\\a.exe"), fc("separate"), fc("end"))))
        rejected(docx(p(fc("begin"), ins("DD"), "<w:fldSimple w:instr=\"QUOTE x\">${t("EAUTO c:\\a.exe")}</w:fldSimple>", fc("end"))))
        rejected(docx(p("<w:fldSimple w:instr=\"PAGE\">", fc("end"), "</w:fldSimple>")))
    }

    @Test
    fun `필드가 없는 w14 conflictIns 문서는 받는다`() {
        accepted(docx(p("<w14:conflictIns w14:id=\"1\">${t("x")}</w14:conflictIns>"), rootAttrs = "mc:Ignorable=\"w14\""))
    }

    @Test
    fun `목차 결과 속 글상자에 PAGE 필드가 통째로 든 문서는 받는다`() {
        val box = textBox(p(field(" PAGE ", t("3"))))
        accepted(docx(p(fc("begin"), ins(" TOC \\o \"1-3\" \\h \\z \\u "), fc("separate"), field(" PAGEREF _Toc1 \\h "), box) + p(t("끝"), fc("end"))))
    }

    @Test
    fun `하이퍼링크 결과 속 글상자에 DATE 필드가 든 문서는 받는다`() {
        val box = textBox(p(field(" DATE \\@ \"yyyy-MM-dd\" ", t("2026-12-21"))))
        accepted(docx(p(field(" HYPERLINK \"https://example.com\" ", t("링크") + box))))
    }

    @Test
    fun `보통 Word 문서 — PAGE 필드 · 결과 글자의 DDE · 글꼴 확장 요소는 받는다`() {
        val rpr = "<w:r><w:rPr><w14:ligatures w14:val=\"standard\"/></w:rPr><w:instrText> NUMPAGES </w:instrText></w:r>"
        accepted(docx(p(field(" PAGE ", t("DDEAUTO 는 필드 이름이다"))) + p(fc("begin"), rpr, fc("separate"), t("2"), fc("end"))))
        accepted(docx(p("<w:fldSimple w:instr=\" PAGE \">${t("1")}</w:fldSimple>", t("본문")), rootAttrs = "mc:Ignorable=\"w14\""))
    }

    private companion object {
        const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        const val MC = "http://schemas.openxmlformats.org/markup-compatibility/2006"
        const val W14 = "http://schemas.microsoft.com/office/word/2010/wordml"
        const val WPS = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
        const val WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
        const val V = "urn:schemas-microsoft-com:vml"
    }

    @Test
    fun `바깥 자료를 불러오는 DATABASE · INCLUDE · RD 필드도 거절한다`() {
        for (code in listOf(" DATABASE \\d x.xlsx \\s x ", " include x.docx ", " RD x.docx ")) rejected(docx(field(code)))
        accepted(docx(field(" DATE ") + field(" PAGE ")))
    }

    /** 안쪽 결과를 비우거나 거짓으로 적은 필드 */
    private fun quote(cache: String = "") = field(" QUOTE 68 68 69 65 85 84 79 ", cache)

    @Test
    fun `안쪽 필드가 바깥 필드의 이름을 만들면 적힌 결과와 무관하게 거절한다`() {
        val args = ins(" \"c:\\a.exe\" ")
        for (inner in listOf(quote(), quote(t("PAGE")), "<w:fldSimple w:instr=\"QUOTE x\"/>")) {
            for (before in listOf("", " ", "DD", "INCLUDE ", "IMPOR")) {
                rejected(docx(p(fc("begin"), if (before.isEmpty()) "" else ins(before), inner, args, fc("separate"), fc("end"))))
            }
        }
        // 지운 글자로 앞을 채워도, 글꼴 번호로 글자를 적어도
        rejected(docx(p(fc("begin"), "<w:r><w:delInstrText>IF</w:delInstrText></w:r>", quote(), args, fc("end"))))
        rejected(docx(p(fc("begin"), "<w:r><w:delInstrText>x</w:delInstrText></w:r>", ins("DDEAUTO c:\\a.exe"), fc("end"))))
        rejected(docx(p(fc("begin"), ins("D"), "<w:r><w:sym w:font=\"Arial\" w:char=\"0044\"/></w:r>", ins("E c:\\a.exe"), fc("end"))))
        // 이름이 정해진 뒤의 안쪽 필드는 받는다
        accepted(docx(p(fc("begin"), ins(" IF "), field(" PAGE "), ins(" = 1 \"a\" \"b\" "), fc("separate"), t("a"), fc("end"))))
        accepted(docx(p(fc("begin"), ins("="), field("PAGE"), ins("-1"), fc("separate"), t("0"), fc("end"))))
    }

    @Test
    fun `조각 사이의 탭 · 줄바꿈 · 버려지는 공백으로 이름을 나누거나 붙여도 거절한다`() {
        fun bare(s: String) = "<w:instrText>$s</w:instrText>"
        for (gap in listOf("<w:tab/>", "<w:br/>", "<w:cr/>")) {
            rejected(docx(p(fc("begin"), "<w:r>${bare("DDEAUTO")}$gap${bare("c:\\a.exe")}</w:r>", fc("end"))))
        }
        rejected(docx(p(fc("begin"), "<w:r>${bare("DD")}${bare(" EAUTO c:\\a.exe")}</w:r>", fc("end"))))
        rejected(docx(p(fc("begin"), "<w:r>${bare("INCLUDE ")}${bare(" PICTURE \"//evil/a\"")}</w:r>", fc("end"))))
        rejected(docx(p(field(" ".repeat(70_000) + "INCLUDEPICTURE \"//evil/a\""))))
    }

    @Test
    fun `편지 병합의 바깥 자료 연결과 너무 깊은 요소를 거절한다`() {
        val merge = "<w:mailMerge><w:linkToQuery/><w:dataType w:val=\"odbc\"/><w:connectString w:val=\"DBQ=//evil/a.xls\"/></w:mailMerge>"
        assertTrue("편지 병합" in rejected(docx(merge)).message.orEmpty())
        accepted(docx("<w:mailMerge><w:mainDocumentType w:val=\"formLetters\"/></w:mailMerge>"))
        rejected(docx("<w:p>".repeat(2000) + "</w:p>".repeat(2000)))
        accepted(docx("<w:tbl>".repeat(300) + "</w:tbl>".repeat(300)))
    }
}
