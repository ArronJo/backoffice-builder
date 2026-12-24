package backoffice.pii

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class PiiTest {
    /** docs/08. 개인정보 마스킹 규칙.md §2 의 처리시스템 칸 예시를 그대로 맞춰 본다 (§3-3) */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "RRN|740421-1234567|740421-1******",
            "FOREIGNER_RN|020421-7123456|020421-7******",
            "DRIVER_LICENSE|11-91-123456-74|11-91-******-*4",
            "PASSPORT|M12345678|M********",
            "SECURITIES_NO|123456789|1****6789",
            "BANK_ACCOUNT|1234567899|12345****9",
            "CARD_NO|1234-5678-9012-0001|1234-5678-****-000*",
            "CARD_NO|3123-456789-01234|3123-4567**-**23*",
            "NAME_KO|김화|김*",
            "NAME_KO|김연화|김*화",
            "NAME_KO|을지문덕|을**덕",
            "NAME_KO|강아지풀잎|강***잎",
            "NAME_EN|'Kim, Minsoo'|'Kim, ******'",
            "CUSTOMER_ID|1069431234|106943****",
            "PHONE|010-789-1234|010-789-****",
            "VETERAN_NO|31-412346|31-4****6",
            "VETERAN_NO|31-4123456|31-4*****6",
            "VETERAN_NO|31-41234567|31-4******7",
            "EMAIL|abcdef@example.com|abc***@example.com",
            "ADDRESS_BASE|서울시 영등포구 63로|서울시 영등포구 63로",
            "ADDRESS_DETAIL|50 101동|***",
            "ID|Abcdef|<개인정보>",
            "FREE_FORM|아무 값|<개인정보>",
        ],
    )
    fun `문서의 예시와 같다`(
        type: PiiType,
        input: String,
        expected: String,
    ) {
        assertEquals(expected, PiiMasker.mask(type, input))
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = ["RRN|12345", "NAME_KO|김", "PHONE|123", "CARD_NO|1234", "EMAIL|ab@x.com", "VETERAN_NO|31-12"])
    fun `규칙에 맞출 수 없으면 통째로 바꾼다`(
        type: PiiType,
        input: String,
    ) {
        assertEquals(PiiMasker.REPLACEMENT, PiiMasker.mask(type, input))
    }

    @Test
    fun `파일 이름은 확장자를 두고 앞 이름의 첫 · 끝 글자만 남긴다`() {
        assertEquals("홍*****증.jpg", PiiMasker.mask(PiiType.FILE_NAME, "홍길동_신분증.jpg"))
        assertEquals("가*.pdf", PiiMasker.mask(PiiType.FILE_NAME, "가나.pdf"))
        assertEquals("*.png", PiiMasker.mask(PiiType.FILE_NAME, "a.png"))
        assertEquals("r****e", PiiMasker.mask(PiiType.FILE_NAME, "readme"))
        // 점 뒤가 너무 길면 확장자로 보지 않는다
        assertEquals("a***************z", PiiMasker.mask(PiiType.FILE_NAME, "a.bcdefghijklmnoz"))
    }

    @Test
    fun `문장 속 개인정보 모양만 바꾸고 업무 번호는 두다`() {
        assertEquals("고객 주민번호 <개인정보> 확인", PiiPatterns.redact("고객 주민번호 740421-1234567 확인"))
        assertEquals("문자 <개인정보> · <개인정보>", PiiPatterns.redact("문자 010-1234-5678 · a.b@example.com"))
        assertEquals("주문 ORD-U261027-N000123", PiiPatterns.redact("주문 ORD-U261027-N000123"))
    }

    data class Contact(
        @Pii(PiiType.NAME_KO) val name: String,
        val relation: String,
    )

    data class Customer(
        @Pii(PiiType.NAME_KO) val name: String?,
        @Pii(PiiType.RRN) val rrn: String?,
        @Pii(PiiType.PHONE) val phones: List<String>,
        val memo: String,
        val contacts: List<Contact>,
        @Pii(PiiType.FREE_FORM) val extra: Map<String, Any>,
    )

    private val sample =
        Customer(
            "홍길동",
            "740421-1234567",
            listOf("010-1234-5678", "010-9876-5432"),
            "고객 주민번호 740421-1234567 확인",
            listOf(Contact("김연화", "배우자")),
            mapOf("x" to "y"),
        )

    private fun mapper(
        mode: PiiJson.Mode,
        listener: PiiJson.UndeclaredListener = PiiJson.UndeclaredListener { },
    ) = JsonMapper
        .builder()
        .addModule(KotlinModule.Builder().build())
        .addModule(PiiJson.module(mode, listener))
        .build()

    @Test
    fun `응답은 @Pii 칸을 가리고 중첩 DTO 도 따른다`() {
        val json = mapper(PiiJson.Mode.RESPONSE).writeValueAsString(sample)
        assertEquals(
            """{"name":"홍*동","rrn":"740421-1******","phones":["010-1234-****","010-9876-****"],""" +
                """"memo":"고객 주민번호 740421-1234567 확인","contacts":[{"name":"김*화","relation":"배우자"}],"extra":"<개인정보>"}""",
            json,
        )
    }

    @Test
    fun `원문 보기 권한이 켜진 동안은 원문이고 건수를 센다`() {
        val (json, counts) = PiiReveal.run { mapper(PiiJson.Mode.RESPONSE).writeValueAsString(sample) }
        assertEquals(true, "740421-1234567" in json && "홍길동" in json)
        assertEquals(mapOf(PiiType.RRN to 1, PiiType.NAME_KO to 2, PiiType.PHONE to 2, PiiType.FREE_FORM to 1), counts)
        assertEquals(true, "\"rrn\":\"740421-1******\"" in mapper(PiiJson.Mode.RESPONSE).writeValueAsString(sample))
    }

    @Test
    fun `감사 로그는 늘 가리고 @Pii 없는 칸은 패턴으로 지우며 칸 이름을 알린다`() {
        val found = mutableListOf<String>()
        val json = PiiReveal.run { mapper(PiiJson.Mode.AUDIT) { found += it }.writeValueAsString(sample) }.first
        assertEquals(true, "740421-1234567" !in json && "\"memo\":\"고객 주민번호 <개인정보> 확인\"" in json, json)
        assertEquals(listOf("memo"), found)
    }

    @Test
    fun `파일 이름의 개인정보 — 번호 · e-mail 은 찾고, 날짜 · 일련번호 · 배율 표기는 찾지 않는다`() {
        for (n in listOf(
            "740421-1234567.pdf",
            "a_7404211234567.pdf",
            "740421_1234567.pdf",
            "신청 01012345678.xlsx",
            "a_010_1234_5678_b.pdf",
            "+82-10-1234-5678.pdf",
            "1234-5678-9012-3456.pdf",
            "3712 345678 90123.pdf",
            "hong@test.com.pdf",
        )) {
            assertTrue(PiiPatterns.inFileName(n), n)
        }
        for (n in listOf(
            "홍길동_신분증.pdf",
            "icon@2x.png",
            "20261224_093016.jpg",
            "10-20260101.pdf",
            "1798075816000.png",
            "1798075816.txt",
            "20260101_1234_5678.pdf",
            "ORD-U261027-N000123.pdf",
        )) {
            assertFalse(PiiPatterns.inFileName(n), n)
        }
    }
}
