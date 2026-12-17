package backoffice.crypto

import java.security.KeyFactory
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KEM
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 비밀번호 전달 — ML-KEM-1024 키 교환 + AES-256-GCM (docs/03. 로그인.md §5-1, 2026-12-17 768 → 1024 — docs/10. 암호화/05. 공개키 암호.md §4).
 * JCA 이름을 `ML-KEM-1024` 로 주므로 다른 크기의 키 파일은 읽을 때 거절된다(InvalidKeySpecException).
 * 화면이 캡슐화 키로 비밀값을 감싸고(`kem`), 그 비밀값으로 내용을 암호화해(`iv` · `data`) 보낸다. 서버는 역캡슐화 키로 푼다.
 * AAD 는 API 경로다 — 다른 API 로 옮긴 암호문은 풀리지 않는다.
 */
class KeyExchange(
    decapsulation: KeyFiles.PemFile,
    encapsulation: KeyFiles.PemFile,
) {
    private val privateKey: PrivateKey
    private val publicKey: PublicKey

    /** 화면에 내려주는 캡슐화 키 — SubjectPublicKeyInfo 에서 뺀 원래 키 1568바이트의 base64url */
    val encapsulationKey: String

    class OpenException(
        message: String,
    ) : IllegalStateException(message)

    init {
        val kf = KeyFactory.getInstance(CryptoAlgorithm.ML_KEM_1024.jca)
        privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(decapsulation.der))
        publicKey = kf.generatePublic(X509EncodedKeySpec(encapsulation.der))
        val spki = publicKey.encoded
        if (spki.size < RAW_PUBLIC_BYTES) throw KeyFiles.KeyFileException("캡슐화 키가 ML-KEM-1024 가 아니다: ${encapsulation.path}")
        val raw = spki.copyOfRange(spki.size - RAW_PUBLIC_BYTES, spki.size)
        encapsulationKey = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        checkPair(decapsulation, encapsulation)
    }

    /** 두 키로 실제로 감싸고 풀어 같은 비밀값이 나오는지 본다 — 다르면 기동을 막는다 (08 §1-8) */
    private fun checkPair(
        d: KeyFiles.PemFile,
        e: KeyFiles.PemFile,
    ) {
        val kem = KEM.getInstance(CryptoAlgorithm.ML_KEM_1024.jca)
        val enc =
            runCatching { kem.newEncapsulator(publicKey).encapsulate() }
                .getOrElse { throw KeyFiles.KeyFileException("캡슐화 키로 감쌀 수 없다: ${e.path}") }
        if (enc.encapsulation().size != CIPHERTEXT_BYTES) throw KeyFiles.KeyFileException("캡슐화 키가 ML-KEM-1024 가 아니다: ${e.path}")
        val back = runCatching { kem.newDecapsulator(privateKey).decapsulate(enc.encapsulation()) }.getOrNull()
        if (back == null || !Digests.equal(back.encoded, enc.key().encoded)) {
            throw KeyFiles.KeyFileException("ML-KEM-1024 쌍이 맞지 않는다: ${d.path} · ${e.path}")
        }
    }

    /** 화면이 보낸 봉투를 연다. 실패 이유는 밖에 알리지 않는다 */
    fun open(
        kem: String,
        iv: String,
        data: String,
        aad: String,
    ): ByteArray {
        try {
            val dec = Base64.getUrlDecoder()
            val ct = dec.decode(kem)
            val ivb = dec.decode(iv)
            if (ct.size != CIPHERTEXT_BYTES || ivb.size != AesGcmCipher.IV_BYTES) throw OpenException("봉투 형식이 맞지 않는다")
            val secret = KEM.getInstance(CryptoAlgorithm.ML_KEM_1024.jca).newDecapsulator(privateKey).decapsulate(ct)
            val c = Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca)
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret.encoded, "AES"), GCMParameterSpec(AesGcmCipher.TAG_BITS, ivb))
            c.updateAAD(aad.toByteArray(Charsets.UTF_8))
            return c.doFinal(dec.decode(data))
        } catch (e: OpenException) {
            throw e
        } catch (_: Exception) {
            throw OpenException("봉투를 열 수 없다")
        }
    }

    companion object {
        const val RAW_PUBLIC_BYTES = 1568
        const val CIPHERTEXT_BYTES = 1568
    }
}
