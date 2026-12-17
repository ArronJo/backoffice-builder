package backoffice.crypto.password

import backoffice.crypto.CryptoAlgorithm
import backoffice.crypto.Hmac
import backoffice.crypto.KeyFiles
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import java.util.Base64

/**
 * 비밀번호 저장 — Argon2id( base64( HMAC-SHA384(페퍼, UTF-8 비밀번호) ) ) (docs/10. 암호화/04. 비밀번호 해시.md §4-1).
 * [legacyPeppers] 는 2026-12-17 전의 HMAC-SHA256 페퍼 — 그 kid 로 만든 저장값을 확인할 때만 쓰고, 로그인에 성공하면 활성 페퍼로 다시 해시한다 (CNSA 2.0).
 * Argon2id 와 저장 문자열은 spring-security-crypto 의 Argon2PasswordEncoder 가 만든다 — 설정값은 직접 넣는다 (§4-4):
 * 메모리 19 MiB · 반복 2 · 병렬 1 (§1-2), 솔트 16바이트 (§3-2), 해시 32바이트.
 *
 * 페퍼는 여러 개를 읽고 [activeKid] 로 새 해시를 만든다 (§4-3). 저장값 = `{p<kid>}` + Argon2PasswordEncoder 문자열.
 * 접두어가 없는 저장값은 kid 1 로 본다 — 페퍼 kid 를 두기 전에 만든 값 (§4-7).
 */
class PasswordHasher(
    peppers: List<KeyFiles.SecretKeyFile>,
    val activeKid: Int,
    legacyPeppers: List<KeyFiles.SecretKeyFile> = emptyList(),
) {
    private val all = peppers.map { it to CryptoAlgorithm.HMAC_SHA384 } + legacyPeppers.map { it to CryptoAlgorithm.HMAC_SHA256 }
    private val macs: Map<Int, Hmac> =
        all.associate { (f, alg) -> (f.kid ?: throw KeyFiles.KeyFileException("페퍼 키의 kid 를 정하지 못했다: ${f.path}")) to Hmac(f, alg) }
    private val encoder = Argon2PasswordEncoder(SALT_BYTES, HASH_BYTES, PARALLELISM, MEMORY_KIB, ITERATIONS)

    init {
        if (peppers.isEmpty()) throw KeyFiles.KeyFileException("페퍼 키 파일이 없다")
        if (macs.size != all.size) {
            throw KeyFiles.KeyFileException(
                "같은 kid 의 페퍼 키가 둘 이상이다: ${all.map { it.first }.groupBy { it.kid }.filterValues { it.size > 1 }.mapValues { e ->
                    e.value.map { it.path }
                }}",
            )
        }
        if (activeKid !in macs) throw KeyFiles.KeyFileException("pepper-active-kid $activeKid 의 페퍼 키 파일이 없다 — 읽은 kid: ${kids()}")
        if (macs.getValue(activeKid).algorithm != CryptoAlgorithm.HMAC_SHA384) {
            throw KeyFiles.KeyFileException("pepper-active-kid $activeKid 는 옛 HMAC-SHA256 페퍼다 — 새 해시는 HMAC-SHA384 페퍼로만 만든다 (pepper 에 두고 pepper-legacy 에서 뺀다)")
        }
    }

    /** 확인 결과 — [UNKNOWN_PEPPER] 는 저장값의 페퍼 kid 가 설정에 없어 맞는지 알 수 없는 경우 (§4-3-2) */
    enum class Verdict { MATCH, MISMATCH, UNKNOWN_PEPPER }

    /** 저장값 비교에 쓸 더미 — 페퍼가 없는 저장값도 같은 비용을 쓰게 한다 */
    private val dummy: String by lazy { encoder.encode(peppered(activeKid, "dummy-${System.nanoTime()}"))!! }

    fun hash(password: String): String = "{p$activeKid}" + encoder.encode(peppered(activeKid, password))!!

    /** 저장값의 페퍼 kid 가 설정에 없어도 Argon2id 한 번을 돈다 — 응답 시간으로 구분되지 않게 */
    fun verify(
        password: String,
        stored: String,
    ): Verdict {
        val (kid, body) = split(stored)
        if (kid !in macs) {
            encoder.matches(peppered(activeKid, password), dummy)
            return Verdict.UNKNOWN_PEPPER
        }
        return if (encoder.matches(peppered(kid, password), body)) Verdict.MATCH else Verdict.MISMATCH
    }

    fun matches(
        password: String,
        stored: String,
    ): Boolean = verify(password, stored) == Verdict.MATCH

    /** 저장값의 비용 인자가 지금 설정보다 낮거나 활성 페퍼가 아니면 로그인에 성공했을 때 다시 해시한다 (§4-5 · §4-3) */
    fun needsRehash(stored: String): Boolean {
        val (kid, body) = split(stored)
        return kid != activeKid || encoder.upgradeEncoding(body)
    }

    /** 설정에서 읽은 페퍼 kid (오름차순) */
    fun kids(): List<Int> = macs.keys.sorted()

    private fun peppered(
        kid: Int,
        password: String,
    ): String = Base64.getEncoder().encodeToString(macs.getValue(kid).mac(password.toByteArray(Charsets.UTF_8)))

    /** 기동 로그 한 줄 (§4-6) */
    fun describe(): String =
        "Argon2id m=${MEMORY_KIB}KiB t=$ITERATIONS p=$PARALLELISM salt=${SALT_BYTES}B hash=${HASH_BYTES}B " +
            "pepper=${macs.entries.sortedBy { it.key }.joinToString(" · ") { "kid ${it.key} ${it.value.algorithm.algorithmName}" }} active-kid=$activeKid (${libraries()})"

    companion object {
        /** 접두어가 없는 저장값의 페퍼 kid (§4-7) */
        const val LEGACY_KID = 1

        /** 저장값의 페퍼 kid — `{p<kid>}` 접두어. 없으면 [LEGACY_KID] */
        fun pepperKid(stored: String): Int = split(stored).first

        private fun split(stored: String): Pair<Int, String> {
            if (!stored.startsWith("{p")) return LEGACY_KID to stored
            val end = stored.indexOf('}')
            val text = if (end > 2) stored.substring(2, end) else ""
            val kid = text.toIntOrNull()?.takeIf { it in 1..0xFFFF && it.toString() == text } ?: return LEGACY_KID to stored
            return kid to stored.substring(end + 1)
        }

        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
        const val PARALLELISM = 1
        const val MEMORY_KIB = 19456
        const val ITERATIONS = 2

        /** 알고리즘과 해시를 만드는 라이브러리 · 버전 — 도움말 화면 (docs/16. 화면.md §1-24). 버전은 실행 중인 jar 에서 읽는다 */
        fun implementation(): String = "${CryptoAlgorithm.ARGON2ID.algorithmName} (${libraries()})"

        private fun libraries(): String =
            "spring-security-crypto ${version(Argon2PasswordEncoder::class.java)}, bcprov ${version(org.bouncycastle.crypto.generators.Argon2BytesGenerator::class.java)}"

        private fun version(c: Class<*>): String =
            c.`package`.implementationVersion
                ?: c.protectionDomain.codeSource
                    ?.location
                    ?.path
                    ?.substringAfterLast('/')
                    ?.substringBeforeLast(".jar")
                    ?.substringAfterLast('-')
                ?: "확인 불가"
    }
}
