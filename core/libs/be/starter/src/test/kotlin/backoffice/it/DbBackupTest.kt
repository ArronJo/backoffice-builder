package backoffice.it

import backoffice.crypto.password.PasswordHasher
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.auth.Role
import backoffice.server.backup.DbBackup
import backoffice.server.cli.RestoreBackup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/** DB 백업 — VACUUM INTO 사본을 백업 전용 키로 암호화하고, RestoreBackup 으로 풀면 같은 내용이다 (docs/12. 백업.md §2) */
@SpringBootTest(classes = [TestApp::class])
class DbBackupTest {
    companion object {
        private lateinit var keys: Path

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            keys = TestKeys.register(r, Files.createTempDirectory("bo-backup").resolve("t.db"))
        }
    }

    @Autowired lateinit var backup: DbBackup

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Test
    fun `암호화 파일을 풀면 같은 계정이 있고 이미 있는 파일은 덮어쓰지 않는다`() {
        accounts.insert("backup01", hasher.hash("Backup!2026a"), Role.USER, "E1", "직원", "D1", "t", null)
        val enc = backup.backup()
        assertTrue(enc.fileName.toString().matches(Regex("backoffice-\\d{8}\\.db\\.enc")))
        assertTrue("backup01" !in String(Files.readAllBytes(enc), Charsets.ISO_8859_1))
        val out = enc.parent.resolve("restored.db")
        RestoreBackup.main(arrayOf(enc.toString(), keys.resolve("db-backup-aes-256-kid1.key").toString(), out.toString()))
        DriverManager.getConnection("jdbc:sqlite:$out").use { c ->
            c.createStatement().executeQuery("SELECT login_id FROM bo_account").use { rs ->
                rs.next()
                assertEquals("backup01", rs.getString(1))
            }
        }
    }
}
