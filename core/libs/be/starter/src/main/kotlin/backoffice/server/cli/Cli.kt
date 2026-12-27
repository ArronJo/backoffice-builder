package backoffice.server.cli

import backoffice.crypto.BackupFiles
import backoffice.crypto.KeyFiles
import backoffice.server.db.DbTime
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.system.exitProcess

/**
 * primary-owner 비상 도구 — 서버 파일에 닿는 사람만 쓴다 (docs/05. 계정 그룹.md §3-2 · §3-2-1 · §3-2-2).
 * 키를 읽지 않는다 (docs/10. 암호화/08. 키 사용.md §1-5). DB 만 연다. 비밀번호는 여기서 받지 않는다.
 *  - reset  : 잠금을 풀고 재설정 대기로 표시하고 세션을 지운다 — 서버가 다음 기동 때 임시번호를 내고, 재설정 팝업에서 새 비밀번호를 받는다
 *  - unlock : 잠금만 푼다 — 비밀번호는 그대로다. 실패 횟수를 0 으로 되돌린다
 * 사용법: `ResetPrimaryOwner <DB 파일>` (reset) · `UnlockPrimaryOwner <DB 파일>` (unlock)
 */
private object PrimaryOwner {
    fun run(
        args: Array<String>,
        name: String,
        reset: Boolean,
    ) {
        if (args.size != 1) usage("$name <DB 파일>")
        val db = Path.of(args[0])
        if (!Files.isRegularFile(db)) fail("DB 파일이 없다: $db")
        DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}?busy_timeout=5000").use { c ->
            c.autoCommit = false
            val id =
                c.prepareStatement("SELECT login_id FROM bo_account WHERE role = 'PRIMARY_OWNER'").use { st ->
                    st.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
                } ?: fail("primary-owner 가 없다 — 서버를 띄우면 최초 등록 임시번호가 나온다")
            val sql =
                if (reset) {
                    "UPDATE bo_account SET reset_pending = 1, locked_reason = NULL, locked_at = NULL, failed_count = 0 WHERE login_id = ?"
                } else {
                    // 미사용 기준 시각도 지금으로 — 그대로 두면 장기 미사용으로 잠긴 계정이 로그인하는 순간 다시 잠긴다 (Accounts.unlock 과 같다)
                    "UPDATE bo_account SET locked_reason = NULL, locked_at = NULL, failed_count = 0, idle_reset_at = ${DbTime.NOW} WHERE login_id = ?"
                }
            c.prepareStatement(sql).use {
                it.setString(1, id)
                it.executeUpdate()
            }
            if (reset) {
                c.prepareStatement("DELETE FROM bo_session WHERE login_id = ?").use {
                    it.setString(1, id)
                    it.executeUpdate()
                }
            }
            c.commit()
            println(
                if (reset) {
                    "primary-owner($id) 재설정 대기로 표시했다 — 서버를 다시 띄우면 재설정 임시번호가 서버 로그에 나온다"
                } else {
                    "primary-owner($id) 잠금을 풀었다 — 비밀번호는 그대로다"
                },
            )
        }
    }
}

object ResetPrimaryOwner {
    @JvmStatic
    fun main(args: Array<String>) = PrimaryOwner.run(args, "ResetPrimaryOwner", reset = true)
}

object UnlockPrimaryOwner {
    @JvmStatic
    fun main(args: Array<String>) = PrimaryOwner.run(args, "UnlockPrimaryOwner", reset = false)
}

/**
 * 차단 IP 풀기 — 관리자 자신의 IP 가 막혀 화면으로 풀 수 없을 때 (docs/01. 접근 통제.md §2-7). 서버 파일에 닿는 사람만 쓴다.
 * [IP] 를 덮는 차단 항목을 모두 지운다. 서버는 10초 안에 다시 읽는다. 감사 로그는 남기지 않는다 — 서버 로그 · 운영 기록으로 남긴다.
 * 사용법: `UnblockIp <DB 파일> <IP>`
 */
object UnblockIp {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size != 2) usage("UnblockIp <DB 파일> <IP>")
        val db = Path.of(args[0])
        if (!Files.isRegularFile(db)) fail("DB 파일이 없다: $db")
        val ip = args[1].trim()
        DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}?busy_timeout=5000").use { c ->
            c.autoCommit = false
            val entries =
                c.prepareStatement("SELECT entry FROM bo_ip_block").use { st ->
                    st.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() }
                }
            val hits =
                entries.filter { e ->
                    runCatching {
                        backoffice.server.web.IpRules
                            .parse(e, limitWidth = false)
                            .matches(ip)
                    }.getOrDefault(e == ip)
                }
            if (hits.isEmpty()) fail("$ip 를 막는 차단 항목이 없다")
            c.prepareStatement("DELETE FROM bo_ip_block WHERE entry = ?").use { st ->
                for (e in hits) {
                    st.setString(1, e)
                    st.executeUpdate()
                }
            }
            c.commit()
            println("차단을 풀었다 — ${hits.joinToString(", ")} (서버는 10초 안에 다시 읽는다)")
        }
    }
}

/**
 * DB 백업 풀기 — 키 관리자가 쓴다 (docs/12. 백업.md §2-5). 쓸 파일이 있으면 덮어쓰지 않는다.
 * 사용법: `RestoreBackup <백업 파일> <백업 키 파일> <풀어 쓸 DB 파일>`
 */
object RestoreBackup {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size != 3) usage("RestoreBackup <백업 파일> <백업 키 파일> <풀어 쓸 DB 파일>")
        val key = KeyFiles.readSecret(Path.of(args[1]), KeyFiles.Purpose.DB_BACKUP, needsKid = true)
        try {
            BackupFiles.decrypt(key, Path.of(args[0]), Path.of(args[2]))
        } catch (e: BackupFiles.BackupException) {
            fail(e.message ?: "풀 수 없다")
        }
        println("풀었다 — ${args[2]}")
    }
}

/**
 * 배포 직전 DB 백업 — 배포 스크립트가 부른다 (docs/25. 배포.md §3). 서버의 매일 백업과 같은 방식이다: `VACUUM INTO` 로 한 순간의 사본을 만들고
 * 백업 전용 키로 암호화한 파일만 남긴다. 이름은 `backoffice-<yyyyMMdd>-<HHmmss>.db.enc` — 매일 백업과 같은 30일 보관이 지운다 (docs/12. 백업.md §1-1).
 * 사용법: `CreateBackup <DB 파일> <백업 키 파일> <백업 폴더>`
 */
object CreateBackup {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size != 3) usage("CreateBackup <DB 파일> <백업 키 파일> <백업 폴더>")
        val db = Path.of(args[0])
        if (!Files.isRegularFile(db)) fail("DB 파일이 없다 — $db")
        val key = KeyFiles.readSecret(Path.of(args[1]), KeyFiles.Purpose.DB_BACKUP, needsKid = true)
        val dir = Path.of(args[2])
        Files.createDirectories(dir, *backoffice.server.config.OwnerOnly.DIR)
        backoffice.server.config.OwnerOnly
            .restrict(dir)
        val stamp =
            java.time.LocalDateTime
                .now(java.time.ZoneId.of("Asia/Seoul"))
                .format(
                    java.time.format.DateTimeFormatter
                        .ofPattern("yyyyMMdd-HHmmss"),
                )
        val target = dir.resolve("backoffice-$stamp.db.enc")
        if (Files.exists(target)) fail("같은 이름의 백업이 있다 — $target")
        val plain = Files.createTempFile(dir, ".vacuum-", ".db")
        Files.delete(plain)
        try {
            DriverManager.getConnection("jdbc:sqlite:$db").use { c ->
                c.prepareStatement("VACUUM INTO ?").use { st ->
                    st.setString(1, plain.toString())
                    st.executeUpdate()
                }
            }
            BackupFiles.encrypt(key, plain, target)
        } finally {
            Files.deleteIfExists(plain)
        }
        println(target)
    }
}

private fun usage(text: String): Nothing {
    System.err.println("사용법: $text")
    exitProcess(2)
}

private fun fail(text: String): Nothing {
    System.err.println("오류: $text")
    exitProcess(1)
}
