package backoffice.crypto

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HMAC — 감사 로그 체인(docs/10. 암호화/03. 해시.md §1-1) · 페퍼 · 서비스 서버 간 서명에 쓴다.
 * 새로 만드는 값은 [CryptoAlgorithm.HMAC_SHA384] 다 (CNSA 2.0, 2026-12-17). [CryptoAlgorithm.HMAC_SHA256] 은
 * 그 전에 만든 감사 로그 체인 줄 · 비밀번호 해시를 확인할 때만 쓴다 — 키 길이는 [keyBytes] 와 같아야 한다.
 */
class Hmac(
    private val key: KeyFiles.SecretKeyFile,
    val algorithm: CryptoAlgorithm = CryptoAlgorithm.HMAC_SHA384,
) {
    init {
        require(algorithm in HMACS) { "HMAC 알고리즘이 아니다: $algorithm" }
        if (key.bytes.size != keyBytes(algorithm)) {
            throw KeyFiles.KeyFileException("${algorithm.algorithmName} 키는 ${keyBytes(algorithm) * BITS}비트여야 한다 (${key.bytes.size * BITS}비트): ${key.path}")
        }
    }

    private val spec = SecretKeySpec(key.bytes, algorithm.jca)

    /** 출력 길이(16진수 글자 수) — HMAC-SHA384 96, HMAC-SHA256 64 */
    val hexLength: Int get() = outputBytes(algorithm) * 2

    /**
     * 용도가 다른 하위 키 — HMAC(이 키, [label]) 를 새 HMAC 키로 쓴다 (RFC 5869 HKDF-Expand 의 첫 블록과 같은 꼴, info = label).
     * 서비스 서버 서명 키에서 회원번호 조회값 키를 나눌 때 쓴다 — 같은 키를 두 용도에 그대로 쓰지 않는다
     */
    fun derive(label: String): Hmac = Hmac(KeyFiles.SecretKeyFile(key.path, key.purpose, key.kid, mac(label.toByteArray(Charsets.UTF_8))), algorithm)

    fun mac(data: ByteArray): ByteArray = Mac.getInstance(algorithm.jca).also { it.init(spec) }.doFinal(data)

    fun macHex(data: ByteArray): String = mac(data).toHexString()

    fun describe(): String = "${algorithm.jca} key=${key.bytes.size * BITS}bit provider=${Mac.getInstance(algorithm.jca).provider.name}"

    companion object {
        private const val BITS = 8
        private val HMACS = setOf(CryptoAlgorithm.HMAC_SHA384, CryptoAlgorithm.HMAC_SHA256)

        /** 키 길이 = 출력 길이 (RFC 2104 §3 — 출력 길이보다 짧은 키는 권하지 않는다) */
        fun keyBytes(algorithm: CryptoAlgorithm): Int = outputBytes(algorithm)

        fun outputBytes(algorithm: CryptoAlgorithm): Int = if (algorithm == CryptoAlgorithm.HMAC_SHA256) 32 else 48

        /** 키를 파일이 아닌 바이트로 받는 생성 — 시험 · 독립 검증 도구용 */
        fun of(
            bytes: ByteArray,
            algorithm: CryptoAlgorithm = CryptoAlgorithm.HMAC_SHA384,
        ) = Hmac(
            KeyFiles.SecretKeyFile(
                java.nio.file.Path
                    .of("<memory>"),
                KeyFiles.Purpose.AUDIT_LOG_CHAIN,
                null,
                bytes,
            ),
            algorithm,
        )
    }
}

object Digests {
    /** SHA-384 (CNSA 2.0) — 세션 번호 · 1회 권한 · 임시번호 · 첨부 지문 · 요청 지문 */
    fun sha384(data: ByteArray): ByteArray = MessageDigest.getInstance(CryptoAlgorithm.SHA_384.jca).digest(data)

    /** 시간 차이로 값이 새지 않게 비교한다 */
    fun equal(
        a: ByteArray,
        b: ByteArray,
    ): Boolean = MessageDigest.isEqual(a, b)
}
