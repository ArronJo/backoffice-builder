package backoffice.server.account

import backoffice.server.config.BackofficeProperties
import jakarta.servlet.http.HttpServletRequest
import nl.basjes.parse.useragent.UserAgent
import nl.basjes.parse.useragent.UserAgentAnalyzer
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.sqlite.SQLiteConfig
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.Arrays

/**
 * 로그인 흔적의 기기 정보 · 위치 (docs/06. 사용자 관리.md §4-5 ~ §4-7).
 * User-Agent(Client Hints 포함)는 yauaa 로 기기 · 브라우저 · OS 로 나눈다.
 * 위치(나라 · 지역 · 도시)는 IP 위치 DB(별도 SQLite 파일)에서 읽기만 한다. 넣는 것은 scripts/data/import-ip-geo.py. 없거나 찾을 수 없으면 비워 둔다.
 */
@Component
class DeviceInfo(
    props: BackofficeProperties,
) {
    private val log = LoggerFactory.getLogger(DeviceInfo::class.java)

    private val analyzer: UserAgentAnalyzer =
        UserAgentAnalyzer
            .newBuilder()
            .withFields(UserAgent.AGENT_NAME_VERSION, UserAgent.OPERATING_SYSTEM_NAME_VERSION, UserAgent.DEVICE_CLASS, UserAgent.DEVICE_NAME)
            .withCache(1000)
            .hideMatcherLoadStats()
            .build()

    /** IP 위치 DB 파일 — 설정 > IP 위치 DB 화면이 경로를 보여 준다 */
    val geoDb: Path = Path.of(props.geo.db).toAbsolutePath().normalize()

    init {
        // 무엇으로 도는지 기동 로그에 찍는다 — 없으면 크게 알린다
        val source = geoMeta()
        if (source == null) {
            log.warn("!!! IP 위치 DB 가 없다 — 나라 · 지역을 비워 둔다: {}. 대안: python3 -I scripts/data/import-ip-geo.py <dbip-city-lite CSV> --db {}", geoDb, geoDb)
        } else {
            log.info("IP 위치 DB — {} (원본 {}, {}줄, 넣은 시각 {})", geoDb, source["source"], source["rows_in_file"], source["imported_at"])
        }
    }

    private fun open() = if (Files.isRegularFile(geoDb)) SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:$geoDb") else error("IP 위치 DB 없음")

    /** 브라우저 · OS — 하위 버전까지 (예: Chrome 157.0.7390.54 · Mac OS 26.1). 화면에서 나눠 보여 준다 */
    data class Device(
        val browser: String,
        val os: String,
        /** 기기 종류 · 이름 (예: Desktop · Apple Macintosh). 알 수 없으면 종류만 */
        val device: String,
    )

    /** IP 의 위치. 나라는 ISO 코드(예: KR), 지역은 시 · 도 */
    data class Place(
        val country: String?,
        val region: String?,
        val city: String?,
    )

    fun userAgent(req: HttpServletRequest): String {
        val headers =
            listOf("User-Agent", "Sec-CH-UA", "Sec-CH-UA-Platform", "Sec-CH-UA-Platform-Version", "Sec-CH-UA-Full-Version-List")
                .mapNotNull { h -> req.getHeader(h)?.let { "$h: $it" } }
        return headers.joinToString("\n").take(MAX_UA)
    }

    fun parse(stored: String?): Device? {
        if (stored.isNullOrBlank()) return null
        val headers = stored.lines().mapNotNull { l -> l.split(": ", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val ua = analyzer.parse(headers)
        val name = ua.getValue(UserAgent.DEVICE_NAME).takeUnless { it.startsWith("Unknown") }
        return Device(
            ua.getValue(UserAgent.AGENT_NAME_VERSION),
            ua.getValue(UserAgent.OPERATING_SYSTEM_NAME_VERSION),
            listOfNotNull(ua.getValue(UserAgent.DEVICE_CLASS), name).joinToString(" · "),
        )
    }

    /** 넣은 기록(원본 파일 · SHA-384 — 2026-12-17 전 기록은 SHA-256 · 방식 · 줄 수 · 시각) — scripts/data/import-ip-geo.py 가 남긴다. DB 가 없으면 null */
    fun geoMeta(): Map<String, String>? =
        runCatching {
            open().use { c ->
                c.createStatement().executeQuery("SELECT k, v FROM ip_geo_meta").use { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getString(2)) } }
            }
        }.getOrNull()

    /** 위치 DB 의 구간 한 줄 — 시작 · 끝 IP 는 사람이 읽는 꼴 */
    data class Range(
        val start: String,
        val end: String,
        val country: String?,
        val region: String?,
        val city: String?,
    )

    /** [ip] 가 든 구간. 없으면 null — 나라가 ZZ(알 수 없음)여도 구간은 돌려준다 */
    fun range(ip: String): Range? {
        val key = keyOf(ip) ?: return null
        return runCatching {
            open().use { c ->
                c.prepareStatement("SELECT ip_start, ip_end, country, region, city FROM ip_geo WHERE ip_start <= ? ORDER BY ip_start DESC LIMIT 1").use { ps ->
                    ps.setBytes(1, key)
                    ps.executeQuery().use { rs -> if (rs.next() && Arrays.compareUnsigned(rs.getBytes(2), key) >= 0) toRange(rs) else null }
                }
            }
        }.getOrNull()
    }

    /** 검색 조건 — 나라 코드 · 지역은 같은 값, 도시는 들어 있으면(대소문자 무시) */
    data class Filter(
        val country: String? = null,
        val region: String? = null,
        val city: String? = null,
    )

    /** [from] 부터 차례로 [limit] 줄 — 수백만 줄이라 번호 대신 시작 IP 로 넘긴다. from 이 비면 처음부터 */
    fun ranges(
        from: String?,
        limit: Int,
        filter: Filter = Filter(),
    ): List<Range> {
        val key = if (from.isNullOrBlank()) ByteArray(KEY_SIZE) else keyOf(from) ?: return emptyList()
        val where = StringBuilder("ip_start >= ?")
        val args = mutableListOf<Any>(key)
        filter.country?.let {
            where.append(" AND country = ?")
            args += it
        }
        filter.region?.let {
            where.append(" AND region = ?")
            args += it
        }
        filter.city?.let {
            where.append(" AND city LIKE ? ESCAPE '\\'")
            args += "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        }
        return runCatching {
            open().use { c ->
                c.prepareStatement("SELECT ip_start, ip_end, country, region, city FROM ip_geo WHERE $where ORDER BY ip_start LIMIT ?").use { ps ->
                    args.forEachIndexed { i, a -> if (a is ByteArray) ps.setBytes(i + 1, a) else ps.setString(i + 1, a as String) }
                    ps.setInt(args.size + 1, limit)
                    ps.executeQuery().use { rs -> buildList { while (rs.next()) add(toRange(rs)) } }
                }
            }
        }.getOrDefault(emptyList())
    }

    /** 나라 코드 목록 · 나라의 지역 목록 — 검색 칸의 고르기 목록. 넣은 시각이 바뀌면 다시 읽는다 */
    @Volatile
    private var lists: Pair<String?, MutableMap<String, List<String>>> = null to mutableMapOf()

    fun distinct(country: String?): List<String> {
        val stamp = geoMeta()?.get("imported_at")
        if (lists.first != stamp) lists = stamp to java.util.concurrent.ConcurrentHashMap()
        val k = country ?: ""
        return lists.second.getOrPut(k) {
            runCatching {
                open().use { c ->
                    val sql =
                        if (country == null) {
                            "SELECT DISTINCT country FROM ip_geo WHERE country IS NOT NULL AND country <> 'ZZ' ORDER BY country"
                        } else {
                            "SELECT DISTINCT region FROM ip_geo WHERE country = ? AND region IS NOT NULL AND region <> '' ORDER BY region"
                        }
                    c.prepareStatement(sql).use { ps ->
                        country?.let { ps.setString(1, it) }
                        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    private fun toRange(rs: java.sql.ResultSet) =
        Range(ipOf(rs.getBytes(1)), ipOf(rs.getBytes(2)), rs.getString(3), rs.getString(4)?.ifBlank { null }, rs.getString(5)?.ifBlank { null })

    /** 입력 정리 — 앞뒤 공백과 끝의 점(211.234.10.10. 처럼 붙여 넣은 것)을 뗀다 */
    fun clean(ip: String): String = ip.trim().trimEnd('.').trim()

    /** IP 문자열 → 16바이트 키 (IPv4 는 ::ffff:a.b.c.d). IP 가 아니면 null — scripts/data/import-ip-geo.py · IpGeoLoader 와 같은 꼴 */
    fun keyOf(ip: String): ByteArray? {
        val raw = runCatching { InetAddress.ofLiteral(clean(ip)).address }.getOrNull() ?: return null
        return if (raw.size == IPV4) ByteArray(V4_PREFIX) + byteArrayOf(-1, -1) + raw else raw
    }

    /** 16바이트 키 → IP 문자열. IPv4 로 바꾼 꼴이면 IPv4 로 */
    private fun ipOf(key: ByteArray): String {
        val v4 = key.size == KEY_SIZE && key.copyOfRange(0, V4_PREFIX).all { it == 0.toByte() } && key[V4_PREFIX] == (-1).toByte() && key[V4_PREFIX + 1] == (-1).toByte()
        return InetAddress.getByAddress(if (v4) key.copyOfRange(KEY_SIZE - IPV4, KEY_SIZE) else key).hostAddress
    }

    /** ISO 나라 코드 (예: KR). 사내 IP 등 찾을 수 없으면 null */
    fun country(ip: String): String? = place(ip)?.country

    /** IP 위치 DB 에서 ip 가 든 구간을 찾는다. 구간 키는 16바이트(IPv4 는 ::ffff:a.b.c.d) — scripts/data/import-ip-geo.py 와 같은 꼴 */
    fun place(ip: String): Place? {
        val key = keyOf(ip) ?: return null
        return runCatching {
            open().use { c ->
                c.prepareStatement("SELECT ip_end, country, region, city FROM ip_geo WHERE ip_start <= ? ORDER BY ip_start DESC LIMIT 1").use { ps ->
                    ps.setBytes(1, key)
                    ps.executeQuery().use { rs ->
                        if (!rs.next() || Arrays.compareUnsigned(rs.getBytes(1), key) < 0) return@use null
                        // ZZ 는 DB-IP 의 "알 수 없음"(사설 · 예약 IP)
                        Place(rs.getString(2)?.takeUnless { it == "ZZ" }, rs.getString(3)?.ifBlank { null }, rs.getString(4)?.ifBlank { null })
                    }
                }
            }
        }.getOrNull()?.takeIf { it.country != null || it.region != null || it.city != null }
    }

    /** IP 위치 DB 의 나라 코드 전부 — 위치 차단에서 고를 값 (docs/01. 접근 통제.md §1-10). DB 가 없으면 빈 목록 */
    fun countries(): List<String> = distinct("SELECT DISTINCT country FROM ip_geo WHERE country IS NOT NULL AND country <> 'ZZ' ORDER BY country")

    /** 그 나라의 지역(시 · 도) 전부 */
    fun regions(country: String): List<String> = distinct("SELECT DISTINCT region FROM ip_geo WHERE country = ? AND region IS NOT NULL AND region <> '' ORDER BY region", country)

    private fun distinct(
        sql: String,
        vararg args: String,
    ): List<String> =
        runCatching {
            open().use { c ->
                c.prepareStatement(sql).use { ps ->
                    args.forEachIndexed { i, a -> ps.setString(i + 1, a) }
                    ps.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() }
                }
            }
        }.getOrDefault(emptyList())

    companion object {
        private const val MAX_UA = 2000
        private const val IPV4 = 4
        private const val V4_PREFIX = 10
        private const val KEY_SIZE = 16
    }
}
