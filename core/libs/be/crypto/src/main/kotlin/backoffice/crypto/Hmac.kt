package backoffice.crypto

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** HMAC-SHA256 · SHA-256 — 감사 로그 체인(docs/10. 암호화/03. 해시.md §1-1) · 페퍼 · 세션 번호 해시에 쓴다 */
class HmacSha256(
    private val key: KeyFiles.SecretKeyFile,
) {
    private val spec = SecretKeySpec(key.bytes, CryptoAlgorithm.HMAC_SHA256.jca)

    /**
     * 용도가 다른 하위 키 — HMAC(이 키, [label]) 32바이트를 새 HMAC 키로 쓴다 (RFC 5869 HKDF-Expand 의 첫 블록과 같은 꼴, info = label).
     * 서비스 서버 서명 키에서 회원번호 조회값 키를 나눌 때 쓴다 — 같은 키를 두 용도에 그대로 쓰지 않는다
     */
    fun derive(label: String): HmacSha256 = HmacSha256(KeyFiles.SecretKeyFile(key.path, key.purpose, key.kid, mac(label.toByteArray(Charsets.UTF_8))))

    fun mac(data: ByteArray): ByteArray = Mac.getInstance(CryptoAlgorithm.HMAC_SHA256.jca).also { it.init(spec) }.doFinal(data)

    fun macHex(data: ByteArray): String = mac(data).toHexString()

    fun describe(): String = "${CryptoAlgorithm.HMAC_SHA256.jca} key=256bit provider=${Mac.getInstance(CryptoAlgorithm.HMAC_SHA256.jca).provider.name}"

    companion object {
        /** 키를 파일이 아닌 바이트로 받는 생성 — 시험 · 독립 검증 도구용 */
        fun of(bytes: ByteArray) =
            HmacSha256(
                KeyFiles.SecretKeyFile(
                    java.nio.file.Path
                        .of("<memory>"),
                    KeyFiles.Purpose.AUDIT_LOG_CHAIN,
                    null,
                    bytes,
                ),
            )
    }
}

object Digests {
    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance(CryptoAlgorithm.SHA_256.jca).digest(data)

    /** 시간 차이로 값이 새지 않게 비교한다 */
    fun equal(
        a: ByteArray,
        b: ByteArray,
    ): Boolean = MessageDigest.isEqual(a, b)
}
