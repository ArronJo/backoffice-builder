package backoffice.server.pii

import backoffice.crypto.AesGcmCipher
import backoffice.pii.PiiType
import jakarta.persistence.AttributeConverter

/**
 * `@Pii` 칸의 JPA 변환기 — 엔티티로 저장하면 자동으로 암호화된다 (docs/14. 빌더 구조.md §4-2).
 * DB 칸은 BLOB 이고 암호문 최소 길이 검사 제약이 걸려 있다 (docs/07. 개인정보 처리.md §1-5). AAD 는 종류 이름이다 (10/02 §2-8).
 * 생성 코드는 `@Convert(converter = PiiConverters.Rrn::class)` 처럼 종류마다 하나를 쓴다.
 */
object PiiCrypto {
    @Volatile
    lateinit var cipher: AesGcmCipher

    fun encrypt(
        type: PiiType,
        value: String,
    ): ByteArray = cipher.encrypt(type.name, value.toByteArray(Charsets.UTF_8))

    fun decrypt(
        type: PiiType,
        stored: ByteArray,
    ): String = String(cipher.decrypt(type.name, stored), Charsets.UTF_8)
}

object PiiConverters {
    abstract class Base(
        private val type: PiiType,
    ) : AttributeConverter<String?, ByteArray?> {
        override fun convertToDatabaseColumn(attribute: String?): ByteArray? = attribute?.let { PiiCrypto.encrypt(type, it) }

        override fun convertToEntityAttribute(dbData: ByteArray?): String? = dbData?.let { PiiCrypto.decrypt(type, it) }
    }

    class Rrn : Base(PiiType.RRN)

    class ForeignerRn : Base(PiiType.FOREIGNER_RN)

    class DriverLicense : Base(PiiType.DRIVER_LICENSE)

    class Passport : Base(PiiType.PASSPORT)

    class SecuritiesNo : Base(PiiType.SECURITIES_NO)

    class BankAccount : Base(PiiType.BANK_ACCOUNT)

    class CardNo : Base(PiiType.CARD_NO)

    class NameKo : Base(PiiType.NAME_KO)

    class NameEn : Base(PiiType.NAME_EN)

    class CustomerId : Base(PiiType.CUSTOMER_ID)

    class Phone : Base(PiiType.PHONE)

    class VeteranNo : Base(PiiType.VETERAN_NO)

    class Email : Base(PiiType.EMAIL)

    class AddressBase : Base(PiiType.ADDRESS_BASE)

    class AddressDetail : Base(PiiType.ADDRESS_DETAIL)

    class Id : Base(PiiType.ID)

    class FreeForm : Base(PiiType.FREE_FORM)

    /** 정의 파일의 종류 이름 → 변환기 클래스 이름 (빌더 CLI 가 쓴다) */
    fun converterName(type: PiiType): String = type.name.split('_').joinToString("") { it.lowercase().replaceFirstChar(Char::uppercase) }
}
