package backoffice.crypto

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPairGenerator
import java.time.Instant
import java.util.Base64

/**
 * 시험용 키 파일을 만든다 — 형식은 scripts/keys/gen-secret-key.sh · gen-keypair.sh 와 같다 (docs/10. 암호화/06. 키 발급.md §3).
 * 시험 키는 운영 키와 다르다 (docs/10. 암호화/08. 키 사용.md §1-6). 운영 키는 스크립트로 만든다.
 */
object TestKeyFiles {
    fun secret(
        dir: Path,
        name: String,
        purpose: KeyFiles.Purpose,
        kid: Int? = null,
    ): Path {
        val k = Base64.getUrlEncoder().withoutPadding().encodeToString(Randoms.bytes(32))
        val kidLine = if (kid != null) "\n  \"kid\": \"$kid\"," else ""
        val json =
            """
            {
              "kty": "oct",
              "k": "$k",$kidLine
              "purpose": "${purpose.value}",
              "created": "${Instant.now()}",
              "tool": "TestKeyFiles"
            }
            """.trimIndent()
        return write(dir.resolve(name), json)
    }

    /** ML-KEM-1024 쌍 — `<prefix>.key` · `<prefix>.pub` */
    fun kemPair(
        dir: Path,
        prefix: String,
    ): Pair<Path, Path> {
        val kp = KeyPairGenerator.getInstance("ML-KEM-1024").generateKeyPair()

        fun pem(
            type: String,
            keyType: String,
            der: ByteArray,
        ) = "Algorithm: ML-KEM-1024\nStandard: FIPS 203\nPurpose: key-exchange\nKey-Type: $keyType\nCreated: ${Instant.now()}\nTool: TestKeyFiles\n" +
            "-----BEGIN $type-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $type-----\n"
        return write(dir.resolve("$prefix.key"), pem("PRIVATE KEY", "decapsulation", kp.private.encoded)) to
            write(dir.resolve("$prefix.pub"), pem("PUBLIC KEY", "encapsulation", kp.public.encoded))
    }

    private fun write(
        p: Path,
        text: String,
    ): Path {
        Files.writeString(p, text)
        // POSIX 권한이 없는 파일시스템(Windows NTFS)은 건너뛴다 — 운영 검사(KeyFiles.checkFile)도 그때는 권한을 보지 않는다
        if (Files.getFileStore(p).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("r--------"))
        return p
    }
}
