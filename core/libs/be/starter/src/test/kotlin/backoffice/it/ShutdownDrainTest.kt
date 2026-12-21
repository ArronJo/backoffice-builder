package backoffice.it

import backoffice.server.TestKeys
import backoffice.server.audit.Aggregates
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.test.context.DynamicPropertyRegistry
import java.nio.file.Files
import java.sql.DriverManager

/**
 * 서버를 끌 때 대기 표를 비운다 — 끌 때 쓰는 묶음 기록(Aggregates.flushAll)까지 체인에 넣고 꺼진다.
 * 키를 바꾼 뒤에는 옛 kid 의 대기 줄을 받지 않으므로(docs/10. 암호화/03. 해시.md §3-11) 남은 줄이 있으면 작업기가 멈춘다.
 * 시험이 문맥을 직접 닫아야 해서 @SpringBootTest 대신 직접 띄운다
 */
class ShutdownDrainTest {
    @Test
    fun `끌 때 묶음 기록까지 체인에 넣어 대기 표가 빈다`() {
        val db = Files.createTempDirectory("bo-drain").resolve("t.db")
        val props = mutableMapOf<String, Any>()
        val registry = DynamicPropertyRegistry { name, value -> props[name] = value.get() }
        TestKeys.register(registry, db)
        registry.add("backoffice.geo.db") { db.parent.resolve("ip-geo.db").toString() }
        registry.add("server.port") { "0" }
        val ctx = SpringApplicationBuilder(TestApp::class.java).properties(props).run()
        // 1분 묶음 — 끌 때까지 대기 표에 들어가지 않고 메모리에만 있다
        ctx.getBean(Aggregates::class.java).rateLimited("drain-test", "POST")
        ctx.close()
        DriverManager.getConnection("jdbc:sqlite:$db").use { c ->
            fun count(sql: String) =
                c.createStatement().use { s ->
                    s.executeQuery(sql).use {
                        it.next()
                        it.getLong(1)
                    }
                }
            assertEquals(0L, count("SELECT COUNT(*) FROM bo_audit_outbox"))
            assertEquals(1L, count("SELECT COUNT(*) FROM bo_audit_chain WHERE action = 'RATE_LIMITED' AND actor = 'drain-test'"))
        }
    }
}
