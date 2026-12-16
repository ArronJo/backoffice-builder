package backoffice.crypto

import java.security.SecureRandom
import java.util.Base64

/** 검증된 난수(JDK SecureRandom)로 만드는 값들 — 1회용 번호 · 세션 번호 · 임시 비밀번호 · 등록 임시번호 */
object Randoms {
    private val random = SecureRandom()
    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val DIGIT = "23456789"

    fun bytes(n: Int): ByteArray = ByteArray(n).also(random::nextBytes)

    /** 32바이트 난수의 base64url (패딩 없음, 43자) — docs/03. 로그인.md §5-12 · §6-12 */
    fun token(): Pair<String, ByteArray> {
        val b = bytes(TOKEN_BYTES)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b) to b
    }

    /** 다시 글자로 바꿔 같은지도 본다 — base64 는 마지막 글자의 남는 비트가 달라도 같은 바이트로 풀려, 한 번호에 표기가 여럿 생긴다 */
    fun decodeToken(text: String): ByteArray? =
        runCatching { Base64.getUrlDecoder().decode(text) }
            .getOrNull()
            ?.takeIf { it.size == TOKEN_BYTES && text.length == TOKEN_CHARS && Base64.getUrlEncoder().withoutPadding().encodeToString(it) == text }

    /** 임시 비밀번호 8자리 — 영소 · 영대 · 숫자를 하나 이상씩, 특수문자 없음 (docs/04. 비밀번호.md §5-2). 헷갈리는 글자(l · O · 0 · 1 · I)는 뺐다 */
    fun tempPassword(): String = mixed(listOf(LOWER, UPPER, DIGIT), TEMP_LENGTH)

    /** 등록 임시번호 8자리 — 영소 · 영대 · 숫자를 하나 이상씩 (docs/05. 계정 그룹.md §2-6) */
    fun registrationCode(): String = mixed(listOf(LOWER, UPPER, DIGIT), TEMP_LENGTH)

    private fun mixed(
        classes: List<String>,
        length: Int,
    ): String {
        val all = classes.joinToString("")
        val chars = classes.map { it[random.nextInt(it.length)] }.toMutableList()
        while (chars.size < length) chars += all[random.nextInt(all.length)]
        for (i in chars.indices.reversed()) {
            val j = random.nextInt(i + 1)
            chars[i] = chars[j].also { chars[j] = chars[i] }
        }
        return chars.joinToString("")
    }

    const val TOKEN_BYTES = 32
    const val TOKEN_CHARS = 43
    private const val TEMP_LENGTH = 8
}
