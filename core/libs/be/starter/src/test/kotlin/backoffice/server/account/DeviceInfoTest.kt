package backoffice.server.account

import backoffice.server.config.BackofficeProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.nio.file.Files
import java.sql.DriverManager

/** IP 위치 DB 조회 — scripts/data/import-ip-geo.py 와 같은 16바이트 키 · 구간 (docs/06. 사용자 관리.md §4-7) */
class DeviceInfoTest {
    private fun key(ip: String): ByteArray {
        val raw = InetAddress.ofLiteral(ip).address
        return if (raw.size == 4) ByteArray(10) + byteArrayOf(-1, -1) + raw else raw
    }

    private data class Row(
        val start: String,
        val end: String,
        val country: String,
        val region: String,
        val city: String,
    )

    @Test
    fun `구간 안의 IP 는 나라 · 지역 · 도시, 구간 밖 · 사설(ZZ) · 이상한 값 · DB 없음은 비워 둔다`() {
        val db = Files.createTempDirectory("ip-geo").resolve("ip-geo.db")
        DriverManager.getConnection("jdbc:sqlite:$db").use { c ->
            c.createStatement().execute("CREATE TABLE ip_geo (ip_start BLOB PRIMARY KEY, ip_end BLOB NOT NULL, country TEXT, region TEXT, city TEXT) WITHOUT ROWID")
            c.createStatement().execute("CREATE TABLE ip_geo_meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
            val ps = c.prepareStatement("INSERT INTO ip_geo VALUES (?, ?, ?, ?, ?)")
            listOf(
                Row("10.0.0.0", "10.255.255.255", "ZZ", "", ""),
                Row("211.234.0.0", "211.234.255.255", "KR", "Seoul", "Jung-gu"),
                Row("2001:4860::", "2001:4860:ffff:ffff:ffff:ffff:ffff:ffff", "US", "California", "Mountain View"),
            ).forEach { r ->
                ps.setBytes(1, key(r.start))
                ps.setBytes(2, key(r.end))
                ps.setString(3, r.country)
                ps.setString(4, r.region)
                ps.setString(5, r.city)
                ps.executeUpdate()
            }
        }
        // yauaa 해석기가 무거워 하나만 만든다
        val d = DeviceInfo(BackofficeProperties(geo = BackofficeProperties.Geo(db.toString())))
        assertEquals(DeviceInfo.Place("KR", "Seoul", "Jung-gu"), d.place("211.234.10.10"))
        assertEquals(DeviceInfo.Place("US", "California", "Mountain View"), d.place("2001:4860:4860::8888"))
        assertEquals("KR", d.country("211.234.255.255"))
        assertNull(d.place("211.235.0.0"), "구간 끝 다음")
        assertNull(d.place("10.1.2.3"), "ZZ 는 알 수 없음")
        assertNull(d.place("not-an-ip"))
        Files.delete(db)
        assertNull(d.place("211.234.10.10"), "DB 파일이 없어지면 비워 둔다")
    }
}
