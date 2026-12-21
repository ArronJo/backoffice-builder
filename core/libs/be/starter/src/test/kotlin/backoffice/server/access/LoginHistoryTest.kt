package backoffice.server.access

import backoffice.server.config.DataSourceConfig
import backoffice.server.db.DbTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.jdbc.core.simple.JdbcClient
import org.sqlite.SQLiteDataSource
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/** 지운 로컬 계정의 로그인 기록은 같은 ID 로 들어온 AD 사용자에게 보이지 않는다 — 삭제 경로 · 삭제 기록의 표와 무관하게 (보안 스캔 F17) */
class LoginHistoryTest {
    @TempDir lateinit var dir: Path

    private var n = 0

    private fun db(): JdbcClient {
        val ds = SQLiteDataSource().apply { url = "jdbc:sqlite:${dir.resolve("t${n++}.db")}" }
        DataSourceConfig.flyway(ds).migrate()
        return JdbcClient.create(ds)
    }

    private fun ago(days: Long) = DbTime.format(Instant.now().minus(Duration.ofDays(days)))

    private fun record(
        action: String,
        at: String,
        ip: String? = null,
    ) = """{"action":"$action","actor":"system:t","occurredAt":"$at","method":"POST","request":{},"result":"SUCCESS",""" +
        """"account":{"loginId":"JKim"}${ip?.let { ""","client":{"ip":"$it","browser":"Chrome","os":"Mac OS","device":null}""" } ?: ""}}"""

    private fun chain(
        jdbc: JdbcClient,
        action: String,
        at: String,
        ip: String? = null,
    ) = jdbc
        .sql("INSERT INTO bo_audit_chain (record, prev_hash, hash, occurred_at, actor, action, result, chained_at) VALUES (?, ?, 'h', ?, 'system:t', ?, 'SUCCESS', ?)")
        .params(record(action, at, ip), "p${n++}", at, action, at)
        .update()

    private fun outbox(
        jdbc: JdbcClient,
        action: String,
        at: String,
        ip: String? = null,
    ) = jdbc
        .sql("INSERT INTO bo_audit_outbox (record, row_mac, created_at) VALUES (?, 'm', ?)")
        .params(record(action, at, ip), at)
        .update()

    @Test
    fun `삭제 기록이 체인 · 대기 표 어디에 있든, 화면 삭제 · 인사 배치 삭제 어느 쪽이든 그 앞의 로그인은 보이지 않는다`() {
        for (action in listOf("/api/users/delete", "ACCOUNT_HR_DELETE")) {
            for (inOutbox in listOf(false, true)) {
                val jdbc = db()
                // 지운 계정(앞사람)의 로그인 — 체인과 대기 표에 하나씩
                chain(jdbc, "LOGIN", ago(10), "192.0.2.10")
                outbox(jdbc, "LOGIN", ago(3), "192.0.2.11")
                // 삭제 — 체인 작업기가 아직 옮기지 않았으면 대기 표에 있다
                if (inOutbox) outbox(jdbc, action, ago(2)) else chain(jdbc, action, ago(2))
                // 같은 ID 의 AD 사용자(계정 행 없음)의 로그인
                outbox(jdbc, "LOGIN", ago(0), "192.0.2.99")
                assertEquals(listOf("192.0.2.99"), LoginHistory(jdbc).recent("jkim").map { it.ip }, "$action, 대기 표=$inOutbox")
            }
        }
    }

    @Test
    fun `삭제 기록이 없으면 90일 안의 로그인이 모두 보인다`() {
        val jdbc = db()
        chain(jdbc, "LOGIN", ago(10), "192.0.2.10")
        outbox(jdbc, "LOGIN", ago(0), "192.0.2.99")
        assertEquals(setOf("192.0.2.10", "192.0.2.99"), LoginHistory(jdbc).recent("jkim").map { it.ip }.toSet())
    }
}
