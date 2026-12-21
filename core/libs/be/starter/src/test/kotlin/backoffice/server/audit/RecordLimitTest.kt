package backoffice.server.audit

import backoffice.audit.AuditChainHasher
import backoffice.crypto.Digests
import backoffice.crypto.Hmac
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.lang.reflect.Proxy
import java.time.Instant

/**
 * 감사 레코드 한 줄의 크기 상한 (docs/09. 감사 로그/01. 요구사항.md §2-8-4, 보안 스캔 2026-12-17) —
 * 로그인한 계정의 1MB 본문 · 다운로드 사유가 지울 수 없는 줄에 그대로 쌓이지 않고, 짧은 칸(번호 · ID)은 그대로 남는다.
 * DB 대신 INSERT 의 인자만 모으는 가짜 JdbcClient 로 [AuditWriter.write] 를 직접 부른다
 */
class RecordLimitTest {
    data class ListRequest(
        val q: String,
        val page: String,
        val size: String,
    )

    data class Decide(
        val id: String,
    )

    data class Update(
        val number: String,
        val title: String,
    )

    data class Bulk(
        val number: String,
        val ids: List<String>,
    )

    data class Loose(
        val number: String,
        val extra: Map<String, String>,
    )

    class Unwritable {
        val value: String get() = error("직렬화 실패")
    }

    private val rows = mutableListOf<List<Any?>>()
    private val hasher = AuditChainHasher(mapOf(1 to Hmac.of(ByteArray(48) { (it * 7 + 1).toByte() })), 1)
    private val writer = AuditWriter(fakeJdbc(rows), hasher)
    private val json = JsonMapper.builder().build()
    private val at = Instant.parse("2026-12-17T00:00:00Z")

    /** INSERT 의 인자(record · row_mac · kid)만 모은다 */
    private fun fakeJdbc(into: MutableList<List<Any?>>): JdbcClient {
        val loader = JdbcClient::class.java.classLoader
        val spec =
            Proxy.newProxyInstance(loader, arrayOf(JdbcClient.StatementSpec::class.java)) { proxy, m, args ->
                when (m.name) {
                    "params" -> proxy.also { into += (args[0] as Array<*>).toList() }
                    "update" -> 1
                    else -> throw UnsupportedOperationException(m.name)
                }
            }
        return Proxy.newProxyInstance(loader, arrayOf(JdbcClient::class.java)) { _, m, _ ->
            if (m.name == "sql") spec else throw UnsupportedOperationException(m.name)
        } as JdbcClient
    }

    /** 레코드를 쓰고 대기 표에 들어간 글자열을 돌려준다 — 크기 · rowMac · 대리 문자를 함께 확인한다 */
    private fun write(
        request: Any?,
        extra: AuditWriter.Extra = AuditWriter.Extra(),
    ): String {
        writer.write(writer.record("NOTICE_LIST", "lowuser01", "POST", request, "SUCCESS", extra, at))
        val (stored, mac, kid) = rows.removeAt(rows.size - 1)
        val text = stored as String
        assertTrue(text.toByteArray(Charsets.UTF_8).size <= RecordLimit.MAX_BYTES, "레코드가 ${text.length}자 — 상한을 넘었다")
        assertTrue(hasher.rowMatches(text, mac as String, kid as Int), "rowMac 이 넣은 글자열과 맞지 않는다")
        assertTrue(text.indices.none { lone(text, it) }, "짝 없는 대리 문자가 남았다")
        return text
    }

    private fun tree(text: String): JsonNode = json.readTree(text)

    private fun sha384(s: String) = Digests.sha384(s.toByteArray(Charsets.UTF_8)).toHexString()

    private fun lone(
        s: String,
        i: Int,
    ): Boolean {
        val c = s[i]
        return (c.isHighSurrogate() && !(i + 1 < s.length && s[i + 1].isLowSurrogate())) || (c.isLowSurrogate() && !(i > 0 && s[i - 1].isHighSurrogate()))
    }

    /** 머리 칸(체인 작업기가 읽는 칸)은 줄이지 않는다 */
    private fun assertHead(t: JsonNode) {
        assertEquals("NOTICE_LIST", t.path("action").asString())
        assertEquals("lowuser01", t.path("actor").asString())
        assertEquals("POST", t.path("method").asString())
        assertEquals("SUCCESS", t.path("result").asString())
        assertTrue(t.path("occurredAt").asString().startsWith("2026-12-17"))
    }

    @Test
    fun `상한 아래 레코드는 줄이지 않는다 — 본문이 그대로 남는다`() {
        val content = "가".repeat(4000)
        val t = tree(write(Update("N-1", content)))
        assertEquals(content, t.path("request").path("title").asString())
        assertEquals("N-1", t.path("request").path("number").asString())
        val small = """{"action":"A","request":{"q":"x"}}"""
        assertTrue(RecordLimit.fit(small) === small, "상한 아래 글자열을 다시 만들었다")
    }

    @Test
    fun `로그인한 계정의 1MB 검색어 — 줄은 상한 아래, 쪽 번호는 그대로, 검색어는 앞뒤 · 길이 · SHA-384`() {
        val r = java.util.Random(7)
        val q = String(CharArray(1_000_000) { ('a' + r.nextInt(26)) })
        val t = tree(write(ListRequest(q, "1", "10")))
        assertHead(t)
        val req = t.path("request")
        assertEquals("1", req.path("page").asString())
        assertEquals("10", req.path("size").asString())
        val kept = req.path("q").asString()
        assertTrue(kept.startsWith(q.take(100)) && kept.endsWith(q.takeLast(100)), "검색어의 앞 · 뒤가 남지 않았다")
        assertTrue("전체 1000000자" in kept && sha384(q) in kept, "줄인 검색어에 원래 길이 · SHA-384 가 없다: ${kept.length}자")
    }

    @Test
    fun `다운로드 사유 1MB — download 칸도 상한 아래로, 파일 형식 · 항목은 그대로`() {
        val reason = "사유".repeat(500_000)
        val download = linkedMapOf("reason" to reason, "items" to listOf(mapOf("type" to "이름", "count" to "3")), "fileFormat" to "zip", "encrypted" to "true")
        val t = tree(write(mapOf("number" to "N-7", "id" to "3", "reason" to reason), AuditWriter.Extra(download = download)))
        assertHead(t)
        assertEquals("N-7", t.path("request").path("number").asString())
        val d = t.path("download")
        assertEquals("zip", d.path("fileFormat").asString())
        assertEquals(
            "3",
            d
                .path("items")
                .path(0)
                .path("count")
                .asString(),
        )
        assertTrue(sha384(reason) in d.path("reason").asString(), "줄인 사유에 SHA-384 가 없다")
    }

    @Test
    fun `앞을 0 으로 채운 ID — 줄여도 실제 번호(끝 자리)가 남는다`() {
        val t = tree(write(Decide("0".repeat(900_000) + "4242")))
        val id = t.path("request").path("id").asString()
        assertTrue(id.endsWith("04242"), "ID 의 끝 자리가 사라졌다: …${id.takeLast(20)}")
    }

    @Test
    fun `앞뒤를 공백으로 채운 제목 — 처리기가 떼고 쓴 실제 제목이 남는다`() {
        val title = " ".repeat(400_000) + "실제 제목" + "\t".repeat(400_000)
        val t = tree(write(Update("N-9", title)))
        assertEquals("N-9", t.path("request").path("number").asString())
        val kept = t.path("request").path("title").asString()
        assertTrue(kept.startsWith("실제 제목") && sha384(title) in kept, "실제 제목이 남지 않았다: ${kept.take(40)}")
    }

    @Test
    fun `짧은 값 20만 개 목록 — 번호는 그대로, 목록은 앞 일부와 개수 · SHA-384`() {
        val t = tree(write(Bulk("N-3", List(200_000) { "id$it" })))
        assertEquals("N-3", t.path("request").path("number").asString())
        val ids = t.path("request").path("ids")
        assertEquals("id0", ids.path(0).asString())
        assertTrue("전체 200000개" in ids.path(ids.size() - 1).asString(), "줄인 목록에 원래 개수가 없다")
    }

    @Test
    fun `긴 이름의 칸 여럿 — 칸 안 객체를 통째로 줄이고 번호 · 머리 칸은 남는다`() {
        val extra = (1..200).associate { "k$it" + "x".repeat(5000) to "v$it" }
        val t = tree(write(Loose("N-5", extra)))
        assertHead(t)
        assertEquals("N-5", t.path("request").path("number").asString())
        assertTrue(
            t
                .path("request")
                .path("extra")
                .asString()
                .startsWith("<줄임: "),
            "칸 안 객체가 줄지 않았다",
        )
    }

    @Test
    fun `칸이 아주 많은 본문 — 마지막 단계는 request 를 통째로 줄이고 머리 칸은 남는다`() {
        val many = (1..300).associate { "f$it" to "y".repeat(600) }
        val t = tree(write(many))
        assertHead(t)
        assertTrue(
            t
                .path("request")
                .path("omitted")
                .asString()
                .startsWith("<줄임: "),
            "request 가 줄지 않았다",
        )
    }

    @Test
    fun `이모지 30만 개 — 자르는 자리에서 대리 문자 쌍을 가르지 않는다`() {
        val title = "a" + "😀".repeat(300_000) + "b"
        val kept = tree(write(Update("N-2", title))).path("request").path("title").asString()
        assertTrue(kept.startsWith("a😀") && kept.endsWith("😀b") && "전체 300002자" in kept, "줄인 제목: ${kept.take(10)}…${kept.takeLast(10)}")
    }

    @Test
    fun `레코드를 만들 수 없는 본문은 그대로 실패한다 — 기록 없이 처리하지 않는다(fail-closed)`() {
        assertThrows<Exception> { writer.write(writer.record("NOTICE_LIST", "lowuser01", "POST", Unwritable(), "SUCCESS", occurredAt = at)) }
        assertTrue(rows.isEmpty(), "실패한 레코드를 대기 표에 넣었다")
    }
}
