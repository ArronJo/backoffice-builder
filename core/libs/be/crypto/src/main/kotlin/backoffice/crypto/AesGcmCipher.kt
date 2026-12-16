package backoffice.crypto

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 개인정보 AES-256-GCM — docs/10. 암호화/02. 개인키 암호.md.
 * 저장 형식: 키 ID 2바이트 ‖ 난수 12바이트 ‖ 암호문 ‖ 태그 16바이트 (§2-6). AAD = 키 ID 2바이트 ‖ 종류 이름 UTF-8 (§2-8).
 * 새로 암호화할 때는 [activeKid] 키만 쓰고, 옛 키는 풀기 전용이다 (§3-3).
 */
class AesGcmCipher(
    keys: List<KeyFiles.SecretKeyFile>,
    val activeKid: Int,
    private val usage: UsageCounter = UsageCounter.NONE,
) {
    /** 키 하나로 암호화한 횟수를 센다 — 2³² 상한 (§2-4 · §2-4-1). 상한에 닿으면 예외로 저장을 막는다 */
    fun interface UsageCounter {
        fun beforeEncrypt(kid: Int)

        companion object {
            val NONE = UsageCounter { }
        }
    }

    class DecryptException(
        message: String,
    ) : IllegalStateException(message)

    private val keys: Map<Int, SecretKeySpec> =
        keys.associate { f ->
            val kid = requireNotNull(f.kid) { "AES 키에 kid 가 없다: ${f.path}" }
            kid to SecretKeySpec(f.bytes, "AES")
        }
    val kids: Set<Int> get() = keys.keys

    init {
        require(keys.size == this.keys.size) { "같은 kid 의 AES 키가 둘 이상이다" }
        require(activeKid in this.keys) { "active-kid $activeKid 의 키 파일이 없다 — 읽은 kid: ${this.keys.keys}" }
    }

    fun encrypt(
        aadType: String,
        plaintext: ByteArray,
    ): ByteArray {
        usage.beforeEncrypt(activeKid)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val c = Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca)
        c.init(Cipher.ENCRYPT_MODE, keys.getValue(activeKid), GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(aad(activeKid, aadType))
        val body = c.doFinal(plaintext)
        return ByteBuffer
            .allocate(KID_BYTES + IV_BYTES + body.size)
            .putShort(activeKid.toShort())
            .put(iv)
            .put(body)
            .array()
    }

    /** 태그가 맞지 않으면 값을 쓰지 않고 예외로 끝낸다. 예외 메시지에 값을 넣지 않는다 (§2-7) */
    fun decrypt(
        aadType: String,
        stored: ByteArray,
    ): ByteArray {
        if (stored.size < MIN_BYTES) throw DecryptException("암호문이 너무 짧다")
        val kid = kidOf(stored)
        val key = keys[kid] ?: throw DecryptException("키 ID $kid 의 키가 없다")
        val c = Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca)
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, stored, KID_BYTES, IV_BYTES))
        c.updateAAD(aad(kid, aadType))
        return try {
            c.doFinal(stored, KID_BYTES + IV_BYTES, stored.size - KID_BYTES - IV_BYTES)
        } catch (_: javax.crypto.AEADBadTagException) {
            throw DecryptException("태그 검사 실패")
        }
    }

    /** 기동 로그 한 줄 (docs/10. 암호화/02. 개인키 암호.md §3 · 08 §3-2) — 키 값은 찍지 않는다 */
    fun describe(): String =
        "${CryptoAlgorithm.AES_256_GCM.jca} key=256bit iv=${IV_BYTES}B tag=${TAG_BITS / 8}B active-key-id=$activeKid " +
            "key-ids=${keys.keys.sorted()} provider=${Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca).provider.name}"

    companion object {
        const val KID_BYTES = 2
        const val IV_BYTES = 12
        const val TAG_BITS = 128

        /** 암호문 최소 길이 30바이트 — DB 검사 제약과 같은 값 (docs/07. 개인정보 처리.md §1-5) */
        const val MIN_BYTES = KID_BYTES + IV_BYTES + TAG_BITS / 8
        private val random = SecureRandom()

        fun kidOf(stored: ByteArray): Int = ((stored[0].toInt() and 0xFF) shl 8) or (stored[1].toInt() and 0xFF)

        /** 키 파일이 아닌, 값 하나에만 쓰는 키(업로드 파일의 파일 키)의 키 ID 칸 값 — 키 파일의 kid 는 1 부터다 */
        const val ONE_TIME_KID = 0

        /** 256비트 키 길이 */
        const val KEY_BYTES = 32

        /**
         * 값 하나에만 쓰는 키로 암호화한다 (docs/21. 파일 저장.md §3-2). 형식은 [encrypt] 와 같고 키 ID 칸이 [ONE_TIME_KID] 다.
         * 키를 값마다 새로 만들므로 횟수 상한(§2-4)이 걸리지 않는다
         */
        fun sealOnce(
            key: ByteArray,
            aadType: String,
            plaintext: ByteArray,
        ): ByteArray {
            require(key.size == KEY_BYTES) { "키는 256비트여야 한다" }
            val iv = ByteArray(IV_BYTES).also(random::nextBytes)
            val c = Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca)
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            c.updateAAD(aad(ONE_TIME_KID, aadType))
            val body = c.doFinal(plaintext)
            return ByteBuffer
                .allocate(KID_BYTES + IV_BYTES + body.size)
                .putShort(ONE_TIME_KID.toShort())
                .put(iv)
                .put(body)
                .array()
        }

        /** [sealOnce] 로 만든 값을 푼다. 태그가 맞지 않으면 예외로 끝낸다 */
        fun openOnce(
            key: ByteArray,
            aadType: String,
            stored: ByteArray,
        ): ByteArray {
            require(key.size == KEY_BYTES) { "키는 256비트여야 한다" }
            if (stored.size < MIN_BYTES) throw DecryptException("암호문이 너무 짧다")
            if (kidOf(stored) != ONE_TIME_KID) throw DecryptException("값 하나용 키로 만든 암호문이 아니다")
            val c = Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca)
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, stored, KID_BYTES, IV_BYTES))
            c.updateAAD(aad(ONE_TIME_KID, aadType))
            return try {
                c.doFinal(stored, KID_BYTES + IV_BYTES, stored.size - KID_BYTES - IV_BYTES)
            } catch (_: javax.crypto.AEADBadTagException) {
                throw DecryptException("태그 검사 실패")
            }
        }

        private fun aad(
            kid: Int,
            type: String,
        ): ByteArray {
            val t = type.toByteArray(Charsets.UTF_8)
            return ByteBuffer
                .allocate(KID_BYTES + t.size)
                .putShort(kid.toShort())
                .put(t)
                .array()
        }
    }
}
