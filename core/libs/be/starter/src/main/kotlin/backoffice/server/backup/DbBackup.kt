package backoffice.server.backup

import backoffice.crypto.BackupFiles
import backoffice.server.config.BackofficeProperties
import backoffice.server.config.KeysConfig
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * DB 백업 — 날마다 새벽 2시 30분(한국 시간) `VACUUM INTO` 로 한 순간의 사본을 만들고, 백업 전용 키로 암호화한 파일만 남긴다.
 * 30일 지난 파일을 지운다 (docs/12. 백업.md §2). 장애 복구 전용이다 (§1-2).
 */
@Component
class DbBackup(
    private val jdbc: JdbcClient,
    private val props: BackofficeProperties,
    private val key: KeysConfig.BackupKey,
) {
    private val log = LoggerFactory.getLogger(DbBackup::class.java)
    private val dir: Path get() = Path.of(props.backup.dir).toAbsolutePath().normalize()

    @EventListener(ApplicationReadyEvent::class)
    fun announce() {
        Files.createDirectories(dir)
        log.info("키 db-backup kid={} — DB 백업 {} ({}일 보관)", key.file.kid, dir, props.backup.retentionDays)
    }

    @Scheduled(cron = "0 30 2 * * *", zone = "Asia/Seoul")
    fun daily() {
        runCatching { backup() }.onFailure { log.error("DB 백업 실패: {}", it.javaClass.simpleName) }
        runCatching { prune() }.onFailure { log.error("오래된 백업 지우기 실패: {}", it.javaClass.simpleName) }
    }

    /** 암호화 전에 서버가 죽어 남은 평문 사본(.vacuum-*.db)을 지운다 — 기동할 때와 백업을 시작할 때 */
    @jakarta.annotation.PostConstruct
    fun sweepPlain() {
        if (!Files.isDirectory(dir)) return
        runCatching {
            Files.newDirectoryStream(dir, ".vacuum-*.db").use { files -> files.forEach(Files::deleteIfExists) }
        }.onFailure { log.error("평문 백업 사본 지우기 실패: {}", it.javaClass.simpleName) }
    }

    /** 평문 사본은 암호화하는 동안에도 소유자만 읽는다 (POSIX 권한이 없는 파일 시스템은 폴더 권한에 맡긴다) */
    private fun ownerOnly(file: Path) {
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(
                file,
                java.nio.file.attribute.PosixFilePermissions
                    .fromString("rw-------"),
            )
        }
    }

    /** @return 만든 암호화 파일 */
    fun backup(): Path {
        // 평문 사본(VACUUM INTO)이 잠시 놓이는 폴더 — 만들기 전에 700 으로. 사본 파일은 SQLite 기본 권한으로 생긴다 (보안 스캔, 2026-12-11)
        Files.createDirectories(dir, *backoffice.server.config.OwnerOnly.DIR)
        backoffice.server.config.OwnerOnly
            .restrict(dir)
        sweepPlain()
        val day = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE)
        val plain = Files.createTempFile(dir, ".vacuum-", ".db")
        Files.delete(plain)
        val target = dir.resolve("backoffice-$day.db.enc")
        try {
            jdbc.sql("VACUUM INTO ?").param(plain.toString()).update()
            ownerOnly(plain)
            Files.deleteIfExists(target)
            BackupFiles.encrypt(key.file, plain, target)
        } finally {
            Files.deleteIfExists(plain)
        }
        log.info("DB 백업 — {}", target.fileName)
        return target
    }

    fun prune() {
        val limit = Instant.now().minus(Duration.ofDays(props.backup.retentionDays.toLong()))
        Files.list(dir).use { files ->
            files
                // 배포 직전 백업(backoffice-<날짜>-<시각>.db.enc, docs/25. 배포.md §3)도 같은 30일을 따른다
                .filter { it.fileName.toString().matches(Regex("backoffice-\\d{8}(-\\d{6})?\\.db\\.enc")) }
                .filter { Files.getLastModifiedTime(it).toInstant().isBefore(limit) }
                .forEach(Files::delete)
        }
    }
}
