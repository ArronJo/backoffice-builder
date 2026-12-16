package backoffice.server.config

import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.nio.file.Files
import java.nio.file.Path
import javax.sql.DataSource

/**
 * SQLite 파일 하나 (docs/13. 기술 스택.md §2) — WAL · busy_timeout 5초 · 쓰기 트랜잭션은 BEGIN IMMEDIATE.
 * 공통 표(`db/backoffice`, 이력 `bo_flyway_history`)는 DataSource 를 만들 때 먼저 올린다 — 무엇보다 먼저 있어야 한다.
 * 업무 표(`db/migration`)는 Spring Boot 의 Flyway 가 올린다 (§1-14).
 */
@Configuration(proxyBeanMethods = false)
class DataSourceConfig {
    @Bean
    fun dataSource(props: BackofficeProperties): DataSource {
        val path: Path = Path.of(props.db.path).toAbsolutePath().normalize()
        // DB 폴더 700 · 파일 600 — 기동 umask 와 관계없이 (docs/21. 파일 저장.md §2-8).
        // 파일을 600 으로 먼저 만들어 두면 SQLite 가 -wal · -shm 을 같은 권한으로 만든다
        Files.createDirectories(path.parent, *OwnerOnly.DIR)
        if (!Files.exists(path)) Files.createFile(path, *OwnerOnly.FILE)
        OwnerOnly.restrict(path.parent)
        val ds = HikariDataSource()
        ds.poolName = "backoffice-sqlite"
        // secure_delete — 지운 행의 바이트를 0 으로 덮는다. 지운 첨부의 파일 키가 DB 파일의 빈 자리에 남으면 파일별 키의 뜻이 없다 (docs/21. 파일 저장.md §6-5)
        ds.jdbcUrl = "jdbc:sqlite:$path?journal_mode=WAL&busy_timeout=$BUSY_TIMEOUT_MS&transaction_mode=IMMEDIATE&foreign_keys=true&secure_delete=true"
        ds.maximumPoolSize = POOL_SIZE
        flyway(ds).migrate()
        return ds
    }

    companion object {
        /**
         * DB 변경 설정 — 시험도 이것을 쓴다. 앞 판으로 되돌린 서버(코드만 되돌림, docs/25. 배포.md §4)는 자기가 모르는 더 높은 판의 마이그레이션이
         * 기록된 DB 에서도 떠야 한다 — Flyway 의 기본값(`ignoreMigrationPatterns` = `*:future`)이 그것을 허용하고, 시험 `MigrationRulesTest` 가 지킨다
         */
        fun flyway(ds: javax.sql.DataSource): Flyway =
            Flyway
                .configure()
                .dataSource(ds)
                .locations("classpath:db/backoffice")
                .table("bo_flyway_history")
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .load()

        /** 다른 쓰기가 끝나기를 기다리는 시간 — docs/13. 기술 스택.md §2-3 */
        const val BUSY_TIMEOUT_MS = 5000
        private const val POOL_SIZE = 4
    }
}
