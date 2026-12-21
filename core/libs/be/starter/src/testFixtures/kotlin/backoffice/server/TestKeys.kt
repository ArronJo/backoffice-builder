package backoffice.server

import backoffice.crypto.KeyFiles
import backoffice.crypto.TestKeyFiles
import org.springframework.test.context.DynamicPropertyRegistry
import java.nio.file.Files
import java.nio.file.Path

/**
 * 시험용 키 · DB · 폴더를 임시 폴더에 만들고 설정에 넣는다 — 운영 키와 다른 키다 (docs/10. 암호화/08. 키 사용.md §1-6).
 * `@DynamicPropertySource` 에서 부른다. [extraPepperKids] 를 주면 kid 를 단 페퍼 파일(`password-pepper-hmac-sha384-kid<kid>.key`)을 더 만들고
 * [pepperActiveKid] 로 새 해시를 만든다 — 첫 페퍼 `password-pepper-hmac-sha384.key` 는 kid 가 없어 kid 1 이다 (docs/10. 암호화/04. 비밀번호 해시.md §4-3).
 */
object TestKeys {
    fun register(
        r: DynamicPropertyRegistry,
        db: Path,
        extraPepperKids: List<Int> = emptyList(),
        pepperActiveKid: Int = 1,
        autoBlock: Boolean = false,
    ): Path {
        val dir = Files.createTempDirectory("bo-keys")
        val aes = TestKeyFiles.secret(dir, "personal-data-aes-256-kid1.key", KeyFiles.Purpose.PERSONAL_DATA, 1)
        val hmac = TestKeyFiles.secret(dir, "audit-log-hmac-sha384-kid1.key", KeyFiles.Purpose.AUDIT_LOG_CHAIN, 1)
        val pepper = TestKeyFiles.secret(dir, "password-pepper-hmac-sha384.key", KeyFiles.Purpose.PASSWORD_PEPPER)
        val peppers = listOf(pepper) + extraPepperKids.map { TestKeyFiles.secret(dir, "pepper-$it.key", KeyFiles.Purpose.PASSWORD_PEPPER, it) }
        val backup = TestKeyFiles.secret(dir, "db-backup-aes-256-kid1.key", KeyFiles.Purpose.DB_BACKUP, 1)
        val uploadKey = TestKeyFiles.secret(dir, "upload-file-aes-256-kid1.key", KeyFiles.Purpose.UPLOAD_FILE, 1)
        val (kem, kemPub) = TestKeyFiles.kemPair(dir, "kem")
        r.add("backoffice.keys.aes.files") { aes.toString() }
        r.add("backoffice.keys.aes.active-kid") { "1" }
        r.add("backoffice.keys.hmac") { hmac.toString() }
        r.add("backoffice.keys.hmac-active-kid") { "1" }
        // 키 교체 시점은 시험에서 비운다 — 업무 서버 설정의 kid 2 값이 시험 키(kid 1)와 맞지 않게
        r.add("backoffice.keys.hmac-kid-from") { "" }
        r.add("backoffice.keys.pepper") { peppers.joinToString(",") }
        r.add("backoffice.keys.pepper-active-kid") { pepperActiveKid.toString() }
        // 옛 HMAC-SHA256 키(확인 전용)는 시험에서 비운다 — 업무 서버 설정의 ../keys 경로를 읽지 않게
        r.add("backoffice.keys.hmac-legacy") { "" }
        r.add("backoffice.keys.pepper-legacy") { "" }
        r.add("backoffice.keys.kem") { kem.toString() }
        r.add("backoffice.keys.kem-public") { kemPub.toString() }
        r.add("backoffice.keys.backup") { backup.toString() }
        r.add("backoffice.keys.upload") { uploadKey.toString() }
        r.add("backoffice.upload.dir") { dir.resolve("uploads").toString() }
        r.add("backoffice.db.path") { db.toString() }
        // 로고 · 파비콘 경로는 서버를 띄운 폴더 기준이라 시험 작업 폴더(be/)에서는 없다 — 시험에서는 기본 그림으로 (docs/16. 화면.md §1-37)
        r.add("backoffice.branding.logo") { "" }
        r.add("backoffice.branding.favicon") { "" }
        r.add("backoffice.backup.dir") { dir.resolve("backups").toString() }
        r.add("backoffice.log.dir") { dir.resolve("logs").toString() }
        r.add("backoffice.access.allow") { "127.0.0.1,::1" }
        // 시험은 한 IP 에서 빠르게 많이 부른다 — IP 자동 차단은 IpBlockTest 만 켠다
        r.add("backoffice.access.block.auto") { autoBlock.toString() }
        return dir
    }
}
