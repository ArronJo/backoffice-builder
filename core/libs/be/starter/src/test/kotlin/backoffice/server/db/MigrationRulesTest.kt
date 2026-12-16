package backoffice.server.db

import backoffice.server.config.DataSourceConfig
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.io.TempDir
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.sqlite.SQLiteDataSource
import java.nio.file.Path

/** 배포 · 되돌리기의 전제 (docs/25. 배포.md §4) — 마이그레이션은 더하기만, 앞 판은 더 높은 판 DB 에서도 뜬다 */
class MigrationRulesTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `앞 판으로 되돌린 서버는 자기가 모르는 더 높은 판이 기록된 DB 에서도 뜬다`() {
        val ds = SQLiteDataSource().apply { url = "jdbc:sqlite:${dir.resolve("t.db")}" }
        DataSourceConfig.flyway(ds).migrate()
        // 새 판이 V999 를 더한 뒤 앞 판으로 되돌린 상태
        ds.connection.use { c ->
            c.createStatement().use {
                it.execute(
                    "INSERT INTO bo_flyway_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) " +
                        "VALUES ((SELECT MAX(installed_rank) + 1 FROM bo_flyway_history), '999', 'future', 'SQL', 'V999__future.sql', 0, 'release', CURRENT_TIMESTAMP, 0, 1)",
                )
            }
        }
        assertDoesNotThrow { DataSourceConfig.flyway(ds).migrate() }
        assertDoesNotThrow { DataSourceConfig.flyway(ds).validate() }
    }

    @Test
    fun `V29 부터의 마이그레이션은 표 · 칸을 지우거나 이름을 바꾸지 않는다 — 앞 판 코드가 그대로 읽어야 한다`() {
        val bad = Regex("""\b(DROP\s+TABLE|DROP\s+COLUMN|RENAME)\b""", RegexOption.IGNORE_CASE)
        val files = PathMatchingResourcePatternResolver().getResources("classpath:db/backoffice/V*__*.sql")
        assertTrue(files.isNotEmpty(), "마이그레이션을 찾지 못했다")
        val broken =
            files.filter { r ->
                val version =
                    r.filename!!
                        .removePrefix("V")
                        .substringBefore("__")
                        .toInt()
                version >= ADDITIVE_FROM &&
                    bad.containsMatchIn(
                        r.inputStream
                            .use { String(it.readAllBytes()) }
                            .lines()
                            .filterNot { it.trimStart().startsWith("--") }
                            .joinToString("\n"),
                    )
            }
        assertTrue(broken.isEmpty(), "지우거나 이름을 바꾸는 마이그레이션: ${broken.map { it.filename }}")
    }

    private companion object {
        /** 이 판부터 더하기만 — V18 의 DROP TABLE 은 규칙 전이다 (2026-12-16) */
        const val ADDITIVE_FROM = 29
    }
}
