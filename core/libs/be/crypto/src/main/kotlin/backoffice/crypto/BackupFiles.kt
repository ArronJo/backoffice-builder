package backoffice.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * DB 백업 파일 암호화 — docs/12. 백업.md §2-2 · §2-3.
 * 파일 = 머리글 `BOBK1` ‖ 키 ID 2바이트 ‖ 난수 12바이트 ‖ 암호문 ‖ 태그 16바이트. AAD = 머리글 ‖ 키 ID.
 * 암호화는 JDK GCM, 풀기는 BouncyCastle GCM 으로 흘려 읽고 태그가 맞을 때만 결과 파일을 만든다. 한 파일 64GiB 까지 (GCM 상한).
 */
object BackupFiles {
    private val MAGIC = "BOBK1".toByteArray(Charsets.US_ASCII)
    private const val MAX_BYTES = 64L * 1024 * 1024 * 1024 - 32
    private const val BUFFER = 64 * 1024

    class BackupException(
        message: String,
    ) : IllegalStateException(message)

    fun encrypt(
        key: KeyFiles.SecretKeyFile,
        source: Path,
        target: Path,
    ) {
        require(key.purpose == KeyFiles.Purpose.DB_BACKUP) { "DB 백업 키가 아니다" }
        if (Files.size(source) > MAX_BYTES) throw BackupException("백업할 파일이 GCM 상한(64GiB)을 넘는다")
        val kid = requireNotNull(key.kid)
        val iv = Randoms.bytes(AesGcmCipher.IV_BYTES)
        val header = header(kid)
        val c = Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca)
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.bytes, "AES"), GCMParameterSpec(AesGcmCipher.TAG_BITS, iv))
        c.updateAAD(header)
        val tmp = Files.createTempFile(target.toAbsolutePath().parent, ".backup-", ".tmp")
        try {
            Files.newOutputStream(tmp).use { raw ->
                raw.write(header)
                raw.write(iv)
                CipherOutputStream(raw, c).use { out -> Files.newInputStream(source).use { it.transferTo(out) } }
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    /** 쓸 파일이 이미 있으면 덮어쓰지 않는다 (docs/12. 백업.md §2-5). 태그가 맞지 않으면 결과 파일을 남기지 않는다 */
    fun decrypt(
        key: KeyFiles.SecretKeyFile,
        source: Path,
        target: Path,
    ) {
        if (Files.exists(target)) throw BackupException("쓸 파일이 이미 있다 — 덮어쓰지 않는다: $target")
        val tmp = Files.createTempFile(target.toAbsolutePath().parent, ".restore-", ".tmp")
        try {
            DataInputStream(Files.newInputStream(source)).use { input ->
                val header = ByteArray(MAGIC.size + AesGcmCipher.KID_BYTES)
                input.readFully(header)
                if (!header.copyOf(MAGIC.size).contentEquals(MAGIC)) throw BackupException("백업 파일 머리글이 BOBK1 이 아니다")
                val kid = AesGcmCipher.kidOf(header.copyOfRange(MAGIC.size, header.size))
                if (kid != key.kid) throw BackupException("백업 파일의 키 ID($kid)와 키 파일의 kid(${key.kid})가 다르다")
                val iv = ByteArray(AesGcmCipher.IV_BYTES).also(input::readFully)
                val gcm = GCMBlockCipher.newInstance(AESEngine.newInstance())
                gcm.init(false, AEADParameters(KeyParameter(key.bytes), AesGcmCipher.TAG_BITS, iv, header))
                Files.newOutputStream(tmp, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
                    val buf = ByteArray(BUFFER)
                    val outBuf = ByteArray(BUFFER + AesGcmCipher.TAG_BITS / 8)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        val m = gcm.processBytes(buf, 0, n, outBuf, 0)
                        out.write(outBuf, 0, m)
                    }
                    val fin = ByteArray(gcm.getOutputSize(0))
                    val m =
                        try {
                            gcm.doFinal(fin, 0)
                        } catch (_: InvalidCipherTextException) {
                            throw BackupException("태그 검사 실패 — 파일이 바뀌었거나 키가 다르다")
                        }
                    out.write(fin, 0, m)
                }
            }
            Files.move(tmp, target)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun header(kid: Int): ByteArray =
        ByteBuffer
            .allocate(MAGIC.size + AesGcmCipher.KID_BYTES)
            .put(MAGIC)
            .putShort(kid.toShort())
            .array()
}
