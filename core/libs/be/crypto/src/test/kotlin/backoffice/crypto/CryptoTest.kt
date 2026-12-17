package backoffice.crypto

import backoffice.crypto.password.PasswordHasher
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KEM
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class CryptoTest {
    @TempDir lateinit var dir: Path

    private fun aes(kid: Int) = KeyFiles.readSecret(TestKeyFiles.secret(dir, "aes-$kid.key", KeyFiles.Purpose.PERSONAL_DATA, kid), KeyFiles.Purpose.PERSONAL_DATA, true)

    @Test
    fun `저장 형식과 AAD 를 BouncyCastle 로 따로 풀어도 같다`() {
        val key = aes(7)
        val c = AesGcmCipher(listOf(key), 7)
        val stored = c.encrypt("RRN", "740421-1234567".toByteArray())
        assertEquals(7, AesGcmCipher.kidOf(stored))
        assertEquals(2 + 12 + 14 + 16, stored.size)
        val gcm = GCMBlockCipher.newInstance(AESEngine.newInstance())
        val aad = byteArrayOf(0, 7) + "RRN".toByteArray()
        gcm.init(false, AEADParameters(KeyParameter(key.bytes), 128, stored.copyOfRange(2, 14), aad))
        val out = ByteArray(gcm.getOutputSize(stored.size - 14))
        val n = gcm.processBytes(stored, 14, stored.size - 14, out, 0)
        gcm.doFinal(out, n)
        assertEquals("740421-1234567", String(out, 0, 14))
        assertEquals("740421-1234567", String(c.decrypt("RRN", stored)))
    }

    @Test
    fun `종류가 다른 칸으로 옮긴 값 · 바뀐 값은 풀리지 않는다`() {
        val c = AesGcmCipher(listOf(aes(1)), 1)
        val stored = c.encrypt("RRN", "x".toByteArray())
        assertThrows<AesGcmCipher.DecryptException> { c.decrypt("PHONE", stored) }
        stored[stored.size - 1] = (stored[stored.size - 1] + 1).toByte()
        assertThrows<AesGcmCipher.DecryptException> { c.decrypt("RRN", stored) }
    }

    @Test
    fun `새 키로 바꿔도 옛 키 값은 풀리고 새 값은 새 키로 암호화된다`() {
        val k1 = aes(1)
        val k2 = aes(2)
        val old = AesGcmCipher(listOf(k1), 1).encrypt("NAME_KO", "홍길동".toByteArray())
        val c = AesGcmCipher(listOf(k1, k2), 2)
        assertEquals("홍길동", String(c.decrypt("NAME_KO", old)))
        assertEquals(2, AesGcmCipher.kidOf(c.encrypt("NAME_KO", "a".toByteArray())))
    }

    @Test
    fun `비밀번호 해시 — BouncyCastle 로 따로 계산한 값과 같다`() {
        val pepperFile = TestKeyFiles.secret(dir, "password-pepper-hmac-sha384.key", KeyFiles.Purpose.PASSWORD_PEPPER)
        val pepper = KeyFiles.readSecret(pepperFile, KeyFiles.Purpose.PASSWORD_PEPPER, false, PasswordHasher.LEGACY_KID, bytes = 48)
        val h = PasswordHasher(listOf(pepper), 1)
        val stored = h.hash("Test!2026aa")
        assertTrue(stored.startsWith("{p1}\$argon2id\$v=19\$m=19456,t=2,p=1\$"), stored)
        assertTrue(h.matches("Test!2026aa", stored))
        assertFalse(h.matches("Test!2026ab", stored))
        assertFalse(h.needsRehash(stored))

        val parts = stored.removePrefix("{p1}").split('$')
        val salt = Base64.getDecoder().decode(parts[4].padEnd((parts[4].length + 3) / 4 * 4, '='))
        val expected = Base64.getDecoder().decode(parts[5].padEnd((parts[5].length + 3) / 4 * 4, '='))
        val peppered = Base64.getEncoder().encodeToString(Hmac(pepper).mac("Test!2026aa".toByteArray()))
        val gen = Argon2BytesGenerator()
        gen.init(
            Argon2Parameters
                .Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(19456)
                .withIterations(2)
                .withParallelism(1)
                .build(),
        )
        val out = ByteArray(32)
        gen.generateBytes(peppered.toByteArray(), out)
        assertArrayEquals(expected, out)
        assertTrue(
            h.describe().startsWith("Argon2id m=19456KiB t=2 p=1 salt=16B hash=32B pepper=kid 1 HMAC-SHA384 active-kid=1 (spring-security-crypto 7.1.2, bcprov 1.87"),
            h.describe(),
        )
    }

    private fun pepper(
        name: String,
        kid: Int?,
    ) = KeyFiles.readSecret(TestKeyFiles.secret(dir, name, KeyFiles.Purpose.PASSWORD_PEPPER, kid), KeyFiles.Purpose.PASSWORD_PEPPER, false, PasswordHasher.LEGACY_KID, bytes = 48)

    @Test
    fun `페퍼 kid — 접두어 없는 옛 값은 kid 1, 새 해시는 활성 kid, 설정에 없는 kid 는 알 수 없음`() {
        val p1 = pepper("password-pepper-hmac-sha384.key", null)
        val p2 = pepper("password-pepper-hmac-sha384-kid2.key", 2)
        val p3 = pepper("password-pepper-hmac-sha384-kid3.key", 3)
        assertEquals(1, p1.kid, "kid 가 없는 페퍼 파일은 kid 1")
        val legacy = PasswordHasher(listOf(p1), 1).hash("Test!2026aa").removePrefix("{p1}")
        assertEquals(1, PasswordHasher.pepperKid(legacy))

        val h = PasswordHasher(listOf(p1, p2), 2)
        assertEquals(PasswordHasher.Verdict.MATCH, h.verify("Test!2026aa", legacy))
        assertEquals(PasswordHasher.Verdict.MISMATCH, h.verify("Test!2026ab", legacy))
        assertTrue(h.needsRehash(legacy), "활성 페퍼가 아니면 다시 해시한다")
        val fresh = h.hash("Test!2026aa")
        assertTrue(fresh.startsWith("{p2}\$argon2id\$"), fresh)
        assertEquals(2, PasswordHasher.pepperKid(fresh))
        assertFalse(h.needsRehash(fresh))
        assertFalse(PasswordHasher(listOf(p2), 2).matches("Test!2026aa", legacy.let { "{p2}$it" }), "다른 페퍼로 만든 값은 맞지 않는다")

        val gone = PasswordHasher(listOf(p3), 3).hash("Test!2026aa")
        assertEquals(PasswordHasher.Verdict.UNKNOWN_PEPPER, h.verify("Test!2026aa", gone))
        assertFalse(h.matches("Test!2026aa", gone))
    }

    @Test
    fun `페퍼 kid — 같은 kid 둘 · 활성 kid 없음 · 범위 밖 kid 는 기동을 막는다`() {
        val p1 = pepper("password-pepper-hmac-sha384.key", null)
        val p1b = pepper("password-pepper-hmac-sha384-kid1.key", 1)
        val p2 = pepper("password-pepper-hmac-sha384-kid2.key", 2)
        assertThrows<KeyFiles.KeyFileException> { PasswordHasher(listOf(p1, p1b), 1) }
        assertThrows<KeyFiles.KeyFileException> { PasswordHasher(listOf(p1, p2), 3) }
        assertThrows<KeyFiles.KeyFileException> { PasswordHasher(emptyList(), 1) }
        val bad = TestKeyFiles.secret(dir, "password-pepper-hmac-sha384-kid0.key", KeyFiles.Purpose.PASSWORD_PEPPER, 0)
        assertThrows<KeyFiles.KeyFileException> { KeyFiles.readSecret(bad, KeyFiles.Purpose.PASSWORD_PEPPER, false, PasswordHasher.LEGACY_KID, bytes = 48) }
    }

    @Test
    fun `화면이 감싼 봉투를 연다 — 다른 API 로 옮기면 열리지 않는다`() {
        val (k, p) = TestKeyFiles.kemPair(dir, "kem")
        val kx =
            KeyExchange(
                KeyFiles.readPem(k, KeyFiles.Purpose.KEY_EXCHANGE, "PRIVATE KEY"),
                KeyFiles.readPem(p, KeyFiles.Purpose.KEY_EXCHANGE, "PUBLIC KEY"),
            )
        // 화면 쪽 — 원래 키 1568바이트를 SubjectPublicKeyInfo 로 감싸 JDK 로 캡슐화한다
        val raw = Base64.getUrlDecoder().decode(kx.encapsulationKey)
        assertEquals(1568, raw.size)
        val spki = KeyFiles.readPem(p, KeyFiles.Purpose.KEY_EXCHANGE, "PUBLIC KEY").der
        assertArrayEquals(raw, spki.copyOfRange(spki.size - 1568, spki.size))
        val pub = KeyFactory.getInstance("ML-KEM").generatePublic(X509EncodedKeySpec(spki))
        val enc = KEM.getInstance("ML-KEM").newEncapsulator(pub).encapsulate()
        val iv = Randoms.bytes(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(enc.key().encoded, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD("/api/auth/login".toByteArray())
        val data = c.doFinal("""{"password":"x"}""".toByteArray())
        val b64 = Base64.getUrlEncoder().withoutPadding()
        val opened = kx.open(b64.encodeToString(enc.encapsulation()), b64.encodeToString(iv), b64.encodeToString(data), "/api/auth/login")
        assertEquals("""{"password":"x"}""", String(opened))
        assertThrows<KeyExchange.OpenException> {
            kx.open(b64.encodeToString(enc.encapsulation()), b64.encodeToString(iv), b64.encodeToString(data), "/api/password/change")
        }
    }

    @Test
    fun `키 파일 검사 — 용도 · kid · 권한이 틀리면 막는다`() {
        val f = TestKeyFiles.secret(dir, "audit-log-hmac-sha384.key", KeyFiles.Purpose.AUDIT_LOG_CHAIN)
        assertThrows<KeyFiles.KeyFileException> { KeyFiles.readSecret(f, KeyFiles.Purpose.PASSWORD_PEPPER, false, bytes = 48) }
        assertThrows<KeyFiles.KeyFileException> { KeyFiles.readSecret(f, KeyFiles.Purpose.AUDIT_LOG_CHAIN, true, bytes = 48) }
        assertThrows<KeyFiles.KeyFileException> { KeyFiles.readSecret(dir.resolve("none.key"), KeyFiles.Purpose.AUDIT_LOG_CHAIN, false, bytes = 48) }
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-r--r--"))
        assertThrows<KeyFiles.KeyFileException> { KeyFiles.readSecret(f, KeyFiles.Purpose.AUDIT_LOG_CHAIN, false, bytes = 48) }
    }

    @Test
    fun `CNSA 2·0 — HMAC-SHA384 키는 384비트, 옛 HMAC-SHA256 페퍼는 확인만 하고 다시 해시한다`() {
        // 키 길이가 알고리즘과 다르면 막는다
        val short = TestKeyFiles.secret(dir, "short.key", KeyFiles.Purpose.AUDIT_LOG_CHAIN, bytes = 32)
        assertThrows<KeyFiles.KeyFileException> { KeyFiles.readSecret(short, KeyFiles.Purpose.AUDIT_LOG_CHAIN, false, bytes = 48) }
        assertThrows<KeyFiles.KeyFileException> { Hmac(KeyFiles.readSecret(short, KeyFiles.Purpose.AUDIT_LOG_CHAIN, false), CryptoAlgorithm.HMAC_SHA384) }
        assertEquals(96, Hmac.of(ByteArray(48)).macHex(byteArrayOf(1)).length)

        // 옛 페퍼(kid 1, HMAC-SHA256)로 만든 저장값 — 새 hasher 는 확인하고, 다시 해시하라고 알린다
        val oldFile = TestKeyFiles.secret(dir, "password-pepper-hmac-sha256.key", KeyFiles.Purpose.PASSWORD_PEPPER, bytes = 32)
        val old = KeyFiles.readSecret(oldFile, KeyFiles.Purpose.PASSWORD_PEPPER, false, PasswordHasher.LEGACY_KID)
        val newer = pepper("password-pepper-hmac-sha384-kid2.key", 2)
        val legacyHash = legacyHashOf(old, "Test!2026aa")
        val h = PasswordHasher(listOf(newer), 2, listOf(old))
        assertEquals(PasswordHasher.Verdict.MATCH, h.verify("Test!2026aa", legacyHash))
        assertTrue(h.needsRehash(legacyHash))
        assertTrue(h.hash("Test!2026aa").startsWith("{p2}"))
        // 옛 페퍼를 활성 kid 로 두면 기동을 막는다
        assertThrows<KeyFiles.KeyFileException> { PasswordHasher(listOf(newer), 1, listOf(old)) }
    }

    /** 2026-12-17 전 방식 그대로 만든 저장값 — Argon2id( base64( HMAC-SHA256(페퍼, 비밀번호) ) ) */
    private fun legacyHashOf(
        pepper: KeyFiles.SecretKeyFile,
        password: String,
    ): String {
        val peppered = Base64.getEncoder().encodeToString(Hmac(pepper, CryptoAlgorithm.HMAC_SHA256).mac(password.toByteArray()))
        return "{p1}" +
            org.springframework.security.crypto.argon2
                .Argon2PasswordEncoder(16, 32, 1, 19456, 2)
                .encode(peppered)
    }

    @Test
    fun `백업 파일 — 풀면 같고, 바뀐 파일은 결과를 남기지 않는다`() {
        val key = KeyFiles.readSecret(TestKeyFiles.secret(dir, "db-backup-aes-256-kid1.key", KeyFiles.Purpose.DB_BACKUP, 1), KeyFiles.Purpose.DB_BACKUP, true)
        val src = dir.resolve("db")
        Files.write(src, Randoms.bytes(200_000))
        val enc = dir.resolve("db.enc")
        BackupFiles.encrypt(key, src, enc)
        assertEquals("BOBK1", String(Files.readAllBytes(enc), 0, 5))
        val out = dir.resolve("restored.db")
        BackupFiles.decrypt(key, enc, out)
        assertArrayEquals(Files.readAllBytes(src), Files.readAllBytes(out))
        assertThrows<BackupFiles.BackupException> { BackupFiles.decrypt(key, enc, out) }
        val bytes = Files.readAllBytes(enc)
        bytes[1000] = (bytes[1000] + 1).toByte()
        Files.write(enc, bytes)
        val out2 = dir.resolve("restored2.db")
        assertThrows<BackupFiles.BackupException> { BackupFiles.decrypt(key, enc, out2) }
        assertFalse(Files.exists(out2))
    }

    @Test
    fun `임시 비밀번호 · 등록 임시번호는 종류를 모두 넣는다`() {
        repeat(200) {
            val p = Randoms.tempPassword()
            assertTrue(p.length == 8 && p.any(Char::isLowerCase) && p.any(Char::isUpperCase) && p.any(Char::isDigit) && p.all(Char::isLetterOrDigit), p)
            val r = Randoms.registrationCode()
            assertTrue(r.length == 8 && r.any(Char::isLowerCase) && r.any(Char::isUpperCase) && r.any(Char::isDigit) && r.all(Char::isLetterOrDigit), r)
        }
        val (t, b) = Randoms.token()
        assertEquals(43, t.length)
        assertArrayEquals(b, Randoms.decodeToken(t))
    }
}
