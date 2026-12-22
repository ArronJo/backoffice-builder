package backoffice.server.config

import backoffice.audit.AuditChainHasher
import backoffice.crypto.AesGcmCipher
import backoffice.crypto.CryptoAlgorithm
import backoffice.crypto.Hmac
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

        /** kid 가 없는 옛 HMAC-SHA256 감사 로그 키의 kid */
        const val AUDIT_LEGACY_KID = 1
    }

    private val log = LoggerFactory.getLogger(KeysConfig::class.java)

    /** 감사 로그 키는 여러 개 — kid 로 가린다. 새 줄은 hmac-active-kid 로 계산한다 (docs/10. 암호화/03. 해시.md §3) */
    @Bean
    fun auditChainHasher(props: BackofficeProperties): AuditChainHasher {
        val files =
            props.keys.hmac
                .filter { it.isNotBlank() }
                .map {
                    KeyFiles.readSecret(Path.of(it.trim()), KeyFiles.Purpose.AUDIT_LOG_CHAIN, needsKid = true, bytes = Hmac.keyBytes(CryptoAlgorithm.HMAC_SHA384)) to
                        CryptoAlgorithm.HMAC_SHA384
                }
        // 2026-12-17 전의 체인 줄(HMAC-SHA256)을 확인할 옛 키 — 그 전 줄이 없으면 비워 둔다 (docs/09. 감사 로그/02. 레코드.md §4)
        val legacy =
            props.keys.hmacLegacy
                .mapNotNull(::existingLegacy)
                .map {
                    KeyFiles.readSecret(
                        it,
                        KeyFiles.Purpose.AUDIT_LOG_CHAIN,
                        needsKid = false,
                        defaultKid = AUDIT_LEGACY_KID,
                        bytes = Hmac.keyBytes(CryptoAlgorithm.HMAC_SHA256),
                    ) to CryptoAlgorithm.HMAC_SHA256
                }
        val all = files + legacy
        if (files.isEmpty()) throw KeyFiles.KeyFileException("감사 로그 키 파일이 없다 — backoffice.keys.hmac")
        val keys = all.associate { (f, alg) -> requireNotNull(f.kid) to Hmac(f, alg) }
        if (keys.size != all.size) {
            throw KeyFiles.KeyFileException(
                "같은 kid 의 감사 로그 키가 둘 이상이다: ${all.map { it.first }.groupBy { it.kid }.filterValues { it.size > 1 }.mapValues { e ->
                    e.value.map { it.path }
                }}",
            )
        }
        // 지금 kid 의 키가 없거나 HMAC-SHA384 가 아니거나, hmac-kid-from 이 틀리면(키 없는 kid · 지금 kid 보다 큼 · hash 모양이 아님) 기동을 막는다
        val kidFrom = AuditChainHasher.parseKidFrom(props.keys.hmacKidFrom)
        val h = AuditChainHasher(keys, props.keys.hmacActiveKid, kidFrom)
        log.info(
            "키 {} — {} kid-from={} input=stored-record-utf8",
            KeyFiles.Purpose.AUDIT_LOG_CHAIN.value,
            h.describe(),
            kidFrom.toSortedMap().mapValues {
                AuditChainHasher.forLog(it.value)
            },
        )
        if (h.activeKidUnpinned()) {
            log.warn(
                "!!! 감사 로그 키 교체 시점 미설정 — backoffice.keys.hmac-kid-from 에 kid {} 의 첫 줄 hash 가 없다. 교체 절차(docs/10. 암호화/03. 해시.md §3-5-1)의 6 · 7단계를 끝낸다",
                h.activeKid,
            )
        }
        return h
    }

    /**
     * 옛 HMAC-SHA256 키(확인 전용) — 설정에 있어도 파일이 없으면 경고만 남기고 넘어간다.
     * 2026-12-17 뒤에 새로 시작한 서버에는 옛 줄 · 옛 해시가 없어 필요 없다. 옛 줄이 있는데 키가 없으면 체인 검사가 어긋남으로 알린다
     */
    private fun existingLegacy(path: String?): Path? {
        val p = path?.trim()?.takeIf { it.isNotEmpty() }?.let(Path::of) ?: return null
        if (java.nio.file.Files
                .exists(p)
        ) {
            return p
        }
        log.warn("옛 HMAC-SHA256 키 없음 ({}) — 2026-12-17 전 감사 로그 줄 · 비밀번호 해시가 없으면 정상이다. 있으면 그 줄 · 계정을 확인할 수 없다", p)
        return null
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
                .filter { it.isNotBlank() }
                .map {
                    KeyFiles.readSecret(
                        Path.of(it.trim()),
                        KeyFiles.Purpose.PASSWORD_PEPPER,
                        needsKid = false,
                        defaultKid = PasswordHasher.LEGACY_KID,
                        bytes = Hmac.keyBytes(CryptoAlgorithm.HMAC_SHA384),
                    )
                }
        // 2026-12-17 전의 HMAC-SHA256 페퍼 — 그 kid 의 저장값을 확인만 하고, 로그인에 성공하면 활성 페퍼로 다시 해시한다 (CNSA 2.0)
        val legacy =
            props.keys.pepperLegacy
                .mapNotNull(::existingLegacy)
                .map {
                    KeyFiles.readSecret(
                        it,
                        KeyFiles.Purpose.PASSWORD_PEPPER,
                        needsKid = false,
                        defaultKid = PasswordHasher.LEGACY_KID,
                        bytes = Hmac.keyBytes(CryptoAlgorithm.HMAC_SHA256),
                    )
                }
        val h = PasswordHasher(files, props.keys.pepperActiveKid, legacy)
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
