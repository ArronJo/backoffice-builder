package backoffice.it

import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.audit.Aggregates
import backoffice.server.audit.ChainWorker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files

/** 요청 횟수 제한 — 로그인 전 IP 당 1분 60건, 넘으면 429 로 바로 거절하고 1분 단위로 묶어 한 줄 남긴다 (docs/02. API 규칙.md §4) */
@SpringBootTest(classes = [TestApp::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RateLimitTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, Files.createTempDirectory("bo-rate").resolve("t.db"))
        }
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var aggregates: Aggregates

    @Autowired lateinit var worker: ChainWorker

    @Autowired lateinit var jdbc: JdbcClient

    @Test
    fun `61번째 요청은 429 이고 묶음 한 줄로 남는다`() {
        // 본문을 바꿔 보낸다 — 같은 요청 거절(docs/02. API 규칙.md §4-4)이 아니라 횟수 제한만 보려고
        val b = Browser(port, spaceRepeats = false)
        val statuses = (1..65).map { b.post("/api/auth/registration/status", mapOf("n" to "$it")).status }
        assertEquals(List(60) { 200 }, statuses.take(60))
        assertTrue(statuses.drop(60).all { it == 429 })
        aggregates.flushAll()
        worker.tick()
        val rec = jdbc.sql("SELECT record FROM bo_audit_chain WHERE action = 'RATE_LIMITED'").query(String::class.java).single()
        assertTrue("\"count\":\"5\"" in rec && "\"result\":\"RATE_LIMITED\"" in rec, rec)
        assertEquals(
            60L,
            jdbc.sql("SELECT COUNT(*) FROM bo_audit_outbox").query(Long::class.java).single() +
                jdbc.sql("SELECT COUNT(*) FROM bo_audit_chain WHERE action = '/api/auth/registration/status'").query(Long::class.java).single(),
        )
    }
}
