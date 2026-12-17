package backoffice.server.config

import backoffice.audit.AuditChainHasher
import backoffice.crypto.AesGcmCipher
import backoffice.crypto.HmacSha256
import backoffice.crypto.KeyExchange
import backoffice.crypto.KeyFiles
import backoffice.crypto.password.PasswordHasher
import backoffice.server.attachment.UploadCipher
import backoffice.server.pii.KeyUsage
import backoffice.server.pii.PiiCrypto
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.nio.file.Path

/**
 * 키를 읽는다 — 경로는 설정, 검사 실패는 기동을 막는다 (docs/10. 암호화/08. 키 사용.md §1-8).
 * 읽은 키의 용도 · 키 ID 를 서버 로그에 한 줄씩 찍는다. 키 값은 찍지 않는다 (§3-2).
 */
@Configuration(proxyBeanMethods = false)
class KeysConfig {
    private companion object {
        const val UPLOAD_USAGE_OFFSET = 0x10000
    }

    private val log = LoggerFactory.getLogger(KeysConfig::class.java)

    @Bean
    fun auditChainHasher(props: BackofficeProperties): AuditChainHasher {
        val f = KeyFiles.readSecret(Path.of(props.keys.hmac), KeyFiles.Purpose.AUDIT_LOG_CHAIN, needsKid = false)
        val h = HmacSha256(f)
        log.info("키 {} — {} input=stored-record-utf8", f.purpose.value, h.describe())
        return AuditChainHasher(h)
    }

    @Bean
    fun aesGcmCipher(
        props: BackofficeProperties,
        usage: KeyUsage,
    ): AesGcmCipher {
        val files =
            props.keys.aes.files
                .map { KeyFiles.readSecret(Path.of(it.trim()), KeyFiles.Purpose.PERSONAL_DATA, needsKid = true) }
        val c = AesGcmCipher(files, props.keys.aes.activeKid, usage)
        log.info("키 {} kid={} active-kid={} — {}", KeyFiles.Purpose.PERSONAL_DATA.value, files.map { it.kid }, c.activeKid, c.describe())
        PiiCrypto.cipher = c
        return c
    }

    @Bean
    fun keyExchange(props: BackofficeProperties): KeyExchange {
        val k = KeyFiles.readPem(Path.of(props.keys.kem), KeyFiles.Purpose.KEY_EXCHANGE, "PRIVATE KEY")
        val p = KeyFiles.readPem(Path.of(props.keys.kemPublic), KeyFiles.Purpose.KEY_EXCHANGE, "PUBLIC KEY")
        val kx = KeyExchange(k, p)
        log.info("키 {} — ML-KEM-1024 쌍 확인 통과 ({} · {})", KeyFiles.Purpose.KEY_EXCHANGE.value, props.keys.kem, props.keys.kemPublic)
        return kx
    }

    /** 페퍼는 여러 개 — kid 가 없는 파일은 kid 1 로 본다. 새 해시는 pepper-active-kid 로 만든다 (docs/10. 암호화/04. 비밀번호 해시.md §4-3) */
    @Bean
    fun passwordHasher(props: BackofficeProperties): PasswordHasher {
        val files =
            props.keys.pepper
                .map { KeyFiles.readSecret(Path.of(it.trim()), KeyFiles.Purpose.PASSWORD_PEPPER, needsKid = false, defaultKid = PasswordHasher.LEGACY_KID) }
        val h = PasswordHasher(files, props.keys.pepperActiveKid)
        log.info("키 {} — {}", KeyFiles.Purpose.PASSWORD_PEPPER.value, h.describe())
        return h
    }

    /** DB 백업 전용 키 — 개인정보 키와 다른 키다 (docs/12. 백업.md §1-4) */
    @Bean
    fun backupKey(props: BackofficeProperties): BackupKey = BackupKey(KeyFiles.readSecret(Path.of(props.keys.backup), KeyFiles.Purpose.DB_BACKUP, needsKid = true))

    /** 업로드 파일 전용 키 — 횟수는 개인정보 키와 겹치지 않게 번호를 띄워 센다 (docs/21. 파일 저장.md §3-2) */
    @Bean
    fun uploadCipher(
        props: BackofficeProperties,
        usage: KeyUsage,
    ): UploadCipher {
        val f = KeyFiles.readSecret(Path.of(props.keys.upload), KeyFiles.Purpose.UPLOAD_FILE, needsKid = true)
        // 옛 키는 풀기 전용 — 파일 본문은 파일 키로 암호화하므로 키를 바꿀 때 DB 의 감싼 키 · 이름만 다시 암호화한다 (§3-7)
        val previous = props.keys.uploadPrevious.map { KeyFiles.readSecret(Path.of(it), KeyFiles.Purpose.UPLOAD_FILE, needsKid = true) }
        val c = AesGcmCipher(listOf(f) + previous, requireNotNull(f.kid)) { kid -> usage.beforeEncrypt(UPLOAD_USAGE_OFFSET + kid) }
        log.info("키 {} kid={} — {}", f.purpose.value, f.kid, c.describe())
        return UploadCipher(c)
    }

    class BackupKey(
        val file: KeyFiles.SecretKeyFile,
    )
}
