package backoffice.it

import backoffice.server.TestKeys
import backoffice.server.system.LocationBlock
import backoffice.server.system.SystemSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/** 해외 IP 차단 · 위치 차단 목록 — 나라를 모르는 IP 는 막지 않는다 (docs/01. 접근 통제.md §1-9 · §1-10) */
@SpringBootTest(classes = [TestApp::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LocationBlockTest {
    companion object {
        private val dir: Path = Files.createTempDirectory("bo-geo")

        /** 시험용 IP 위치 DB — 10.70.1.x 중국 베이징 · 10.70.2.x 한국 서울 · 10.70.3.x 한국 부산. 10.70.9.x 는 DB 에 없다 */
        private fun geoDb(): Path {
            val file = dir.resolve("ip-geo.db")
            DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
                c.createStatement().use {
                    it.execute("CREATE TABLE ip_geo (ip_start BLOB PRIMARY KEY, ip_end BLOB NOT NULL, country TEXT, region TEXT, city TEXT) WITHOUT ROWID")
                    it.execute("CREATE TABLE ip_geo_meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
                    it.execute("INSERT INTO ip_geo_meta VALUES ('source', 'test'), ('rows_in_file', '3'), ('imported_at', 'now')")
                }
                c.prepareStatement("INSERT INTO ip_geo VALUES (?, ?, ?, ?, ?)").use { ps ->
                    for ((n, place) in listOf(1 to ("CN" to "Beijing"), 2 to ("KR" to "Seoul"), 3 to ("KR" to "Busan"))) {
                        ps.setBytes(1, key("10.70.$n.0"))
                        ps.setBytes(2, key("10.70.$n.255"))
                        ps.setString(3, place.first)
                        ps.setString(4, place.second)
                        ps.setString(5, place.second)
                        ps.executeUpdate()
                    }
                }
            }
            return file
        }

        /** 한 번만 만든다 — 설정 값은 여러 번 읽힌다 */
        private val geo: Path by lazy { geoDb() }

        private fun key(ip: String) = ByteArray(10) + byteArrayOf(-1, -1) + InetAddress.getByName(ip).address

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, dir.resolve("t.db"))
            r.add("backoffice.geo.db") { geo.toString() }
            // 127.0.0.1 을 신뢰 프록시로 두고 X-Forwarded-For 로 여러 곳에서 온 것처럼 부른다
            r.add("backoffice.access.allow") { "127.0.0.1,::1,10.70.0.0/16" }
            r.add("backoffice.access.trusted-proxies") { "127.0.0.1" }
            r.add("backoffice.rate.before-login-per-minute") { "100000" }
        }
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var settings: SystemSettings

    @Autowired lateinit var location: LocationBlock

    /** 화면 IP 확인 — 204 통과, 403 거절 */
    private fun gate(ip: String): Int =
        HttpClient
            .newHttpClient()
            .send(
                HttpRequest
                    .newBuilder(URI.create("http://127.0.0.1:$port/ip-check"))
                    .header("X-Forwarded-For", ip)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.discarding(),
            ).statusCode()

    private val cn = "10.70.1.5"
    private val seoul = "10.70.2.5"
    private val busan = "10.70.3.5"
    private val unknown = "10.70.9.5"

    /** IP 차단 묶음 전체 스위치를 켠 채로 돌린다 — 처음 값은 꺼짐 */
    private fun withIpBlock(body: () -> Unit) {
        settings.set(SystemSettings.Switch.IP_BLOCK, true, "test")
        try {
            body()
        } finally {
            settings.set(SystemSettings.Switch.IP_BLOCK, false, "test")
        }
    }

    @Test
    fun `IP 차단 스위치 — 꺼져 있으면 해외 IP 차단 · 직접 등록한 차단 모두 적용하지 않는다`() {
        assertEquals(false, settings.on(SystemSettings.Switch.IP_BLOCK))
        settings.set(SystemSettings.Switch.FOREIGN_BLOCK, true, "test")
        try {
            rule("BLOCK", "GEO", country = "KR", region = "Busan")
            assertEquals(listOf(204, 204), listOf(gate(cn), gate(busan)))
            withIpBlock { assertEquals(listOf(403, 403, 204), listOf(gate(cn), gate(busan), gate(seoul))) }
            assertEquals(listOf(204, 204), listOf(gate(cn), gate(busan)))
        } finally {
            settings.set(SystemSettings.Switch.FOREIGN_BLOCK, false, "test")
            clear()
        }
    }

    @Test
    fun `해외 IP 차단 — 켜면 한국이 아닌 IP 만 막고, 나라를 모르면 허용한다`() =
        withIpBlock {
            assertEquals(listOf(204, 204, 204), listOf(gate(cn), gate(seoul), gate(unknown)))
            settings.set(SystemSettings.Switch.FOREIGN_BLOCK, true, "test")
            try {
                assertEquals(listOf(403, 204, 204, 204), listOf(gate(cn), gate(seoul), gate(busan), gate(unknown)))
            } finally {
                settings.set(SystemSettings.Switch.FOREIGN_BLOCK, false, "test")
            }
            assertEquals(204, gate(cn))
        }

    private fun rule(
        kind: String,
        target: String,
        entry: String = "",
        country: String = "",
        region: String = "",
    ) {
        jdbc
            .sql("INSERT INTO bo_ip_policy (kind, target, entry, country, region, memo, created_by, created_at) VALUES (?, ?, ?, ?, ?, '시험', 'test', 'now')")
            .params(kind, target, entry, country, region)
            .update()
        location.refresh()
    }

    private fun clear() {
        jdbc.sql("DELETE FROM bo_ip_policy").update()
        location.refresh()
    }

    @Test
    fun `직접 등록한 차단 — 해외 IP 차단이 꺼져 있어도 고른 나라 · 지역 · IP 범위만 막는다`() =
        withIpBlock {
            assertEquals(false, settings.on(SystemSettings.Switch.FOREIGN_BLOCK))
            try {
                rule("BLOCK", "GEO", country = "KR", region = "Busan")
                // 부산만 — 서울 · 중국 · 모르는 IP 는 그대로
                assertEquals(listOf(403, 204, 204, 204), listOf(gate(busan), gate(seoul), gate(cn), gate(unknown)))
                rule("BLOCK", "GEO", country = "CN")
                assertEquals(403, gate(cn))
                // IP 범위 — 나라를 모르는 IP 도 범위로는 막힌다
                rule("BLOCK", "IP", entry = "10.70.9.0/24")
                assertEquals(403, gate(unknown))
            } finally {
                clear()
            }
            assertEquals(listOf(204, 204, 204), listOf(gate(busan), gate(cn), gate(unknown)))
        }

    @Test
    fun `허용 IP — 해외 차단 · 직접 등록한 차단에 걸려도 통과한다`() =
        withIpBlock {
            settings.set(SystemSettings.Switch.FOREIGN_BLOCK, true, "test")
            try {
                rule("BLOCK", "GEO", country = "KR", region = "Busan")
                assertEquals(listOf(403, 403), listOf(gate(cn), gate(busan)))
                rule("ALLOW", "IP", entry = cn)
                rule("ALLOW", "IP", entry = "10.70.3.0/24")
                assertEquals(listOf(204, 204, 403), listOf(gate(cn), gate(busan), gate("10.70.1.6")))
            } finally {
                settings.set(SystemSettings.Switch.FOREIGN_BLOCK, false, "test")
                clear()
            }
        }

    @Test
    fun `스크립트로 IP 위치 DB 를 바꾸면 기억한 위치를 버리고 새 값으로 판정한다`() =
        withIpBlock {
            settings.set(SystemSettings.Switch.FOREIGN_BLOCK, true, "test")

            fun move(country: String) {
                DriverManager.getConnection("jdbc:sqlite:$geo").use { c ->
                    c.prepareStatement("UPDATE ip_geo SET country = ? WHERE ip_start = ?").use {
                        it.setString(1, country)
                        it.setBytes(2, key("10.70.1.0"))
                        it.executeUpdate()
                    }
                    c.createStatement().use { it.execute("UPDATE ip_geo_meta SET v = '$country' WHERE k = 'imported_at'") }
                }
                location.refresh()
            }
            try {
                assertEquals(403, gate(cn))
                move("KR")
                assertEquals(204, gate(cn))
            } finally {
                move("CN")
                settings.set(SystemSettings.Switch.FOREIGN_BLOCK, false, "test")
            }
        }
}
