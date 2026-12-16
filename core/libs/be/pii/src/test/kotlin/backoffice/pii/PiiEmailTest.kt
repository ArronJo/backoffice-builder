package backoffice.pii

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** e-mail 가리기 — 정규식 대신 직접 찾는다. 결과는 전과 같고 긴 글자열에서 붙잡히지 않는다 */
class PiiEmailTest {
    private val r = PiiMasker.REPLACEMENT

    @Test
    fun `e-mail 모양만 가린다`() {
        assertEquals("문의 $r 로", PiiPatterns.redact("문의 kyh1234@example.com 로"))
        assertEquals("$r,$r", PiiPatterns.redact("a.b+c@x-y.co.kr,q_1%z@sub.example.org"))
        assertEquals("<$r>", PiiPatterns.redact("<someone@example.com>"))
        // e-mail 이 아닌 것 — 앞부분 없음 · 최상위 한 글자 · 점 없음 · 숫자 최상위
        for (s in listOf("@example.com", "a@b.c", "a@localhost", "a@1.2.3.4", "가@나.다", "a@.com", "@", "a@")) assertEquals(s, PiiPatterns.redact(s))
        // 주민번호 · 전화번호와 함께
        assertEquals("$r / $r", PiiPatterns.redact("740421-1234567 / me@a.io"))
    }

    @Test
    fun `긴 글자열에서도 바로 끝난다`() {
        val size = 1024 * 1024
        val shapes =
            listOf("a", "a@", "a@a.", "a@" + "a.".repeat(120) + "1", "a".repeat(64) + "@" + "a".repeat(255), "1-", "900101-123456 ")
                .map { it.repeat(size / it.length + 1).take(size) }
        for (s in shapes) {
            val t = System.nanoTime()
            PiiPatterns.redact(s)
            val ms = (System.nanoTime() - t) / 1_000_000
            assertTrue(ms < 2000, "${s.take(20)}… ${ms}ms")
        }
    }

    @Test
    fun `구분자 · 전각 표기를 바꾼 개인정보도 가리고, 업무 번호 · 날짜 · 시각은 그대로 둔다`() {
        val r = PiiMasker.REPLACEMENT
        assertEquals("홍길동_$r.pdf", PiiPatterns.redact("홍길동_010.1234.5678.pdf"))
        assertEquals("홍길동_$r.pdf", PiiPatterns.redact("홍길동_010 1234 5678.pdf"))
        assertEquals("홍길동_$r.pdf", PiiPatterns.redact("홍길동_０１０１２３４５６７８.pdf"))
        assertEquals("홍길동_$r.pdf", PiiPatterns.redact("홍길동_０１０－１２３４－５６７８.pdf"))
        assertEquals("주민 $r 확인", PiiPatterns.redact("주민 740421 1234567 확인"))
        assertEquals("주민 $r 확인", PiiPatterns.redact("주민 740421.1234567 확인"))
        assertEquals("카드 $r", PiiPatterns.redact("카드 1234 5678 9012 3456"))
        assertEquals("$r / $r", PiiPatterns.redact("010-1234-5678 / 740421-1234567"))
        for (s in listOf("주문 ORD-U261027-N000123", "2026-12-09T22:18:31.760+09:00", "2026.12.09 22:18", "192.168.100.200", "v1.24.3 build 20261209", "회의 2026 12 09 자료")) {
            assertEquals(s, PiiPatterns.redact(s))
        }
    }

    @Test
    fun `이모지 · 확장 한자가 든 값을 가려도 대리 문자 반쪽이 남지 않는다`() {
        fun whole(s: String?) = Charsets.UTF_8.newEncoder().canEncode(s!!)
        val han = "𠀋"
        val smile = "😀"
        assertEquals("$han*동", PiiMasker.mask(PiiType.NAME_KO, "${han}길동"))
        assertEquals("남*$han", PiiMasker.mask(PiiType.NAME_KO, "남궁$han"))
        assertEquals("홍**$smile", PiiMasker.mask(PiiType.NAME_KO, "홍길동$smile"))
        assertEquals("$smile*", PiiMasker.mask(PiiType.NAME_KO, "$smile$smile"))
        assertEquals("$smile*$smile.pdf", PiiMasker.mask(PiiType.FILE_NAME, "${smile}가$smile.pdf"))
        for (t in PiiType.entries) {
            for (v in listOf("$smile", "$smile$smile$smile$smile$smile", "a$smile@b.com", "${smile}abc@b.com", "12$smile", "AB$smile${smile}1234567", "Kim, $smile")) {
                assertTrue(whole(PiiMasker.mask(t, v)), "$t / $v")
            }
        }
    }

    @Test
    fun `구분자 앞뒤 빈칸 · 나라 번호 표기도 가리고, 꼴이 다른 전화번호는 통째로 가린다`() {
        val r = PiiMasker.REPLACEMENT
        assertEquals("연락 $r 로", PiiPatterns.redact("연락 010 - 1234 - 5678 로"))
        assertEquals("연락 $r 로", PiiPatterns.redact("연락 +82-10-1234-5678 로"))
        assertEquals("연락 $r 로", PiiPatterns.redact("연락 +82 010 1234 5678 로"))
        assertEquals("주민 $r", PiiPatterns.redact("주민 740421 - 1234567"))
        for (s in listOf("2026-12-09T22:18:31.760+09:00", "192.168.100.200", "주문 ORD-U261027-N000123", "합계 1,234 - 567 원")) assertEquals(s, PiiPatterns.redact(s))
        assertEquals("010-1234-****", PiiMasker.mask(PiiType.PHONE, "010-1234-5678"))
        assertEquals("+82-10-1111-****", PiiMasker.mask(PiiType.PHONE, "+82-10-1111-2222"))
        assertEquals(r, PiiMasker.mask(PiiType.PHONE, "010-1234-5678 (내선 1234)"))
        assertEquals(r, PiiMasker.mask(PiiType.PASSPORT, "​​​​​​​​M12345678"))
        assertEquals("******-１２３４５６７".length, PiiMasker.mask(PiiType.RRN, "740421-１２３４５６７")!!.length)
        assertTrue("１" !in PiiMasker.mask(PiiType.RRN, "740421-１２３４５６７")!!.substring(8))
    }
}
