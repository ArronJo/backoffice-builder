package backoffice.crypto

import org.bouncycastle.util.io.pem.PemReader
import tools.jackson.databind.json.JsonMapper
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.Base64

/**
 * 키 파일 읽기 — 형식은 docs/10. 암호화/06. 키 발급.md §3, 기동 검사는 docs/10. 암호화/08. 키 사용.md §1-8.
 * 아래면 [KeyFileException] 으로 기동을 막는다: 파일 없음 · 키 길이 틀림 · `kid` 없음(AES · 백업) · `purpose` 가 그 자리의 용도와 다름 ·
 * 파일 권한이 소유자 밖에 열려 있음. 알고리즘은 메타데이터에서 읽지 않는다 (§3-4) — 코드에 고정한다.
 */
object KeyFiles {
    /** 키 파일의 `purpose` 값 (docs/10. 암호화/06. 키 발급.md §3-3) */
    enum class Purpose(
        val value: String,
    ) {
        PERSONAL_DATA("personal-data-encryption"),
        DB_BACKUP("db-backup"),
        AUDIT_LOG_CHAIN("audit-log-chain"),
        PASSWORD_PEPPER("password-pepper"),
        KEY_EXCHANGE("key-exchange"),
        UPLOAD_FILE("upload-file-encryption"),

        /** 서비스 서버 간 API 서명 (HMAC-SHA384) · 회원번호 조회값 — 개인정보 유출 공지 (시행령 제39조 · 법 제34조) */
        SERVICE_API("service-api"),
    }

    /** 비밀키 하나 — [kid] 는 AES · 백업 · 페퍼 키에만 있다 */
    class SecretKeyFile(
        val path: Path,
        val purpose: Purpose,
        val kid: Int?,
        internal val bytes: ByteArray,
    )

    class KeyFileException(
        message: String,
    ) : IllegalStateException(message)

    private const val SECRET_KEY_BYTES = 32
    private val json = JsonMapper.builder().build()

    /**
     * JWK 비밀키 (`kty: oct`) 를 읽는다. [needsKid] 면 1 ~ 65535 의 `kid` 가 있어야 한다.
     * [defaultKid] 를 주면 `kid` 가 없을 때 그 값으로 본다 — 있으면 같은 범위 검사를 한다 (페퍼, 06. 키 발급.md §3-6-5)
     */
    fun readSecret(
        path: Path,
        purpose: Purpose,
        needsKid: Boolean,
        defaultKid: Int? = null,
        bytes: Int = SECRET_KEY_BYTES,
    ): SecretKeyFile {
        checkFile(path)
        val node = runCatching { json.readTree(Files.readString(path)) }.getOrElse { throw KeyFileException("키 파일이 JWK 가 아니다: $path") }
        if (node.path("kty").asString() != "oct") throw KeyFileException("키 파일의 kty 가 oct 가 아니다: $path")
        val actual = node.path("purpose").asString()
        if (actual != purpose.value) throw KeyFileException("키 파일의 purpose 가 ${purpose.value} 가 아니다 ($actual): $path")
        val key =
            runCatching { Base64.getUrlDecoder().decode(node.path("k").asString()) }
                .getOrElse { throw KeyFileException("키 값(k)이 base64url 이 아니다: $path") }
        if (key.size != bytes) throw KeyFileException("키 길이가 ${bytes * 8}비트가 아니다 (${key.size * 8}비트): $path")
        val kidNode = node.path("kid")
        val kid =
            if (needsKid || (defaultKid != null && !kidNode.isMissingNode)) {
                val text = kidNode.asString()
                text.toIntOrNull()?.takeIf { it in 1..0xFFFF && it.toString() == text }
                    ?: throw KeyFileException("키 파일에 1 ~ 65535 의 kid 가 없다: $path")
            } else {
                defaultKid
            }
        return SecretKeyFile(path, purpose, kid, key)
    }

    /** PEM 키 하나 — 표준 PEM 앞의 머리글(`Purpose: …` 등)은 표시용이지만 엉뚱한 파일을 막는 검사에는 쓴다 (06 §3-6-3) */
    class PemFile(
        val path: Path,
        val type: String,
        val der: ByteArray,
        val headers: Map<String, String>,
    )

    fun readPem(
        path: Path,
        purpose: Purpose,
        expectedType: String,
    ): PemFile {
        // 공개키(캡슐화 키)는 공개해도 된다 — scripts/keys/gen-keypair.sh 도 rw-r--r-- 로 만든다 (docs/10. 암호화/05. 공개키 암호.md §3-1)
        checkFile(path, ownerOnly = expectedType != "PUBLIC KEY")
        val text = Files.readString(path)
        val headers =
            text
                .substringBefore("-----BEGIN")
                .lines()
                .mapNotNull { line -> line.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
                .toMap()
        val actual = headers["Purpose"]
        if (actual != purpose.value) throw KeyFileException("키 파일의 Purpose 가 ${purpose.value} 가 아니다 ($actual): $path")
        val pem = PemReader(StringReader(text)).use { it.readPemObject() } ?: throw KeyFileException("PEM 이 없다: $path")
        if (pem.type != expectedType) throw KeyFileException("PEM 종류가 $expectedType 가 아니다 (${pem.type}): $path")
        return PemFile(path, pem.type, pem.content, headers)
    }

    /** 파일이 있고, 소유자 밖(그룹 · 기타)에 권한이 열려 있지 않은지 본다 (08 §1-4) */
    private fun checkFile(
        path: Path,
        ownerOnly: Boolean = true,
    ) {
        if (!Files.isRegularFile(path)) throw KeyFileException("키 파일이 없다: $path")
        if (!ownerOnly) return
        val perms = runCatching { Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS) }.getOrNull() ?: return
        val open =
            perms.filter {
                it != PosixFilePermission.OWNER_READ && it != PosixFilePermission.OWNER_WRITE && it != PosixFilePermission.OWNER_EXECUTE
            }
        if (open.isNotEmpty()) throw KeyFileException("키 파일 권한이 소유자 밖에 열려 있다 ($open): $path — chmod 400 으로 둔다")
    }
}
