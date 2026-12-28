package backoffice.server.access

import backoffice.server.account.DeviceInfo
import backoffice.server.web.ApiException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.sqlite.SQLiteConfig
import tools.jackson.dataformat.csv.CsvMapper
import tools.jackson.dataformat.csv.CsvReadFeature
import java.io.InputStream
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.sql.Connection
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream

/**
 * 화면에서 올린 DB-IP Lite CSV 를 IP 위치 DB 에 넣는다 (docs/06. 사용자 관리.md §4-7-1). scripts/data/import-ip-geo.py 와 같은 규칙이다.
 * 파일이 커서(도시 판 압축 약 86MB) 업로드 한도(30MB)를 지키려고 25MB 조각으로 받아 임시 파일에 잇고, 다 받으면 뒤에서 넣는다.
 * 한 번에 하나만 받는다. 넣는 동안에도 서버는 위치 조회를 계속한다 — 새로 만들기는 새 표를 다 만든 뒤 바꿔 끼운다.
 */
@Component
class IpGeoLoader(
    private val device: DeviceInfo,
    private val location: backoffice.server.system.LocationBlock,
) {
    private val log = LoggerFactory.getLogger(IpGeoLoader::class.java)

    /** 화면이 1초마다 읽는 진행 상태 */
    data class Status(
        /** IDLE · UPLOADING · LOADING · DONE · FAILED */
        val state: String,
        val source: String?,
        val mode: String?,
        val by: String?,
        val received: Long,
        val total: Long,
        val rows: Long,
        val message: String?,
        val startedAt: String?,
        val finishedAt: String?,
    )

    private class Upload(
        val id: String,
        val name: String,
        val total: Long,
        val file: Path,
        val by: String,
        var received: Long = 0,
        var next: Int = 0,
    )

    private val state = AtomicReference(Status("IDLE", null, null, null, 0, 0, 0, null, null, null))

    @Volatile
    private var upload: Upload? = null

    fun status(): Status = state.get()

    /** 업로드를 연다. 넣는 중이거나 다른 사람이 올리는 중이면 거절한다. 같은 사람이 올리다 만 것은 버리고 새로 받는다 — 창을 닫으면 끝났다는 신호가 오지 않는다 */
    @Synchronized
    fun begin(
        name: String,
        total: Long,
        by: String,
    ): String {
        val busy = state.get().state
        if (busy == "LOADING" || (busy == "UPLOADING" && upload?.by != by)) throw ApiException(409, "GEO_BUSY", "다른 IP 위치 DB 넣기가 진행 중입니다. 끝난 뒤 다시 시도하세요.", "REJECTED_DUPLICATE")
        val n = name.trim()
        if (!NAME.matches(n)) throw ApiException.invalid("DB-IP Lite CSV(dbip-city-lite-연-월.csv.gz 또는 dbip-country-lite-연-월.csv.gz · .csv) 만 올릴 수 있습니다.")
        if (total !in 1..MAX_BYTES) throw ApiException.invalid("파일 크기는 ${MAX_BYTES / MB}MB 까지입니다.")
        val file = Files.createTempFile("ip-geo-", ".part", *backoffice.server.config.OwnerOnly.FILE)
        upload?.file?.let { Files.deleteIfExists(it) }
        val u = Upload(UUID.randomUUID().toString(), n, total, file, by)
        upload = u
        state.set(Status("UPLOADING", n, null, by, 0, total, 0, null, now(), null))
        return u.id
    }

    /** 조각 하나를 잇는다 — 순서대로만 */
    @Synchronized
    fun chunk(
        id: String,
        index: Int,
        size: Long,
        body: InputStream,
    ) {
        val u = upload?.takeIf { it.id == id } ?: throw ApiException.notFound("진행 중인 업로드가 아닙니다. 처음부터 다시 올리세요.")
        if (index != u.next) throw ApiException.invalid("조각 순서가 맞지 않습니다. 처음부터 다시 올리세요.")
        if (size !in 1..CHUNK_BYTES || u.received + size > u.total) throw ApiException.invalid("조각 크기가 맞지 않습니다.")
        Files.newOutputStream(u.file, StandardOpenOption.APPEND).use { body.copyTo(it) }
        u.received += size
        u.next += 1
        state.updateAndGet { it.copy(received = u.received) }
    }

    /** 다 받았으면 뒤에서 넣기 시작한다 */
    @Synchronized
    fun finish(
        id: String,
        mode: String,
    ): Pair<String, String> {
        val u = upload?.takeIf { it.id == id } ?: throw ApiException.notFound("진행 중인 업로드가 아닙니다. 처음부터 다시 올리세요.")
        if (mode != NEW && mode != UPDATE) throw ApiException.invalid("넣는 방식은 새로 만들기 · UPDATE 중 하나입니다.")
        if (u.received != u.total || Files.size(u.file) != u.total) throw ApiException.invalid("파일을 다 받지 못했습니다. 처음부터 다시 올리세요.")
        val sha = sha384(u.file)
        upload = null
        state.set(Status("LOADING", u.name, mode, u.by, u.total, u.total, 0, null, state.get().startedAt, null))
        Thread
            .ofPlatform()
            .name("ip-geo-load")
            .daemon(true)
            .start { load(u, mode, sha) }
        return u.name to sha
    }

    private fun load(
        u: Upload,
        mode: String,
        sha: String,
    ) {
        try {
            val n = write(u, mode, sha)
            state.updateAndGet { it.copy(state = "DONE", rows = n, finishedAt = now(), message = "넣었습니다 — 파일 ${n}줄") }
            // 위치 차단이 기억한 위치를 버린다 — 새 DB 로 다시 찾는다
            location.forget()
            log.info("IP 위치 DB 넣기 끝 — {} ({}, {}줄, 올린 사람 {})", u.name, mode, n, u.by)
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            // 무엇이 틀렸는지만 — 파일 내용은 로그에 남기지 않는다
            val why = (e as? Bad)?.message ?: "파일을 읽거나 DB 에 쓰지 못했습니다 (${e.javaClass.simpleName})"
            state.updateAndGet { it.copy(state = "FAILED", finishedAt = now(), message = "$why. DB 는 그대로입니다.") }
            log.warn("IP 위치 DB 넣기 실패 — {}: {}", u.name, why)
        } finally {
            Files.deleteIfExists(u.file)
        }
    }

    private class Bad(
        message: String,
    ) : RuntimeException(message)

    private fun write(
        u: Upload,
        mode: String,
        sha: String,
    ): Long {
        Files.createDirectories(device.geoDb.parent)
        SQLiteConfig().createConnection("jdbc:sqlite:${device.geoDb}").use { c ->
            runCatching { Files.setPosixFilePermissions(device.geoDb, PosixFilePermissions.fromString("rw-------")) }
            c.createStatement().use { it.execute("PRAGMA journal_mode = WAL") }
            c.autoCommit = false
            try {
                val n = if (mode == NEW) loadNew(c, u.file, u.name) else loadUpdate(c, u.file, u.name)
                // 나라 · 지역 검색용 색인 — scripts/data/import-ip-geo.py 와 같다
                c.createStatement().use { st -> INDEXES.forEach(st::execute) }
                c.createStatement().use { it.execute("CREATE TABLE IF NOT EXISTS ip_geo_meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)") }
                c.prepareStatement("INSERT OR REPLACE INTO ip_geo_meta VALUES (?, ?)").use { ps ->
                    mapOf("source" to u.name, "sha384" to sha, "mode" to mode, "rows_in_file" to n.toString(), "imported_at" to now(), "imported_by" to u.by).forEach { (k, v) ->
                        ps.setString(1, k)
                        ps.setString(2, v)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
                c.commit()
                return n
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception,
            ) {
                c.rollback()
                throw e
            }
        }
    }

    /** (시작, 끝, 나라, 지역, 도시) 를 차례로 — 3칸 나라 판, 8칸 도시 판 */
    private fun rows(
        file: Path,
        name: String,
        each: (ByteArray, ByteArray, String?, String?, String?) -> Unit,
    ): Long {
        val raw = Files.newInputStream(file).buffered()
        val input: InputStream = if (name.endsWith(".gz")) GZIPInputStream(raw, BUF) else raw
        var n = 0L
        input.use { inp ->
            CSV.readerFor(Array<String>::class.java).readValues<Array<String>>(inp).use { values ->
                while (values.hasNextValue()) {
                    val r = values.nextValue()
                    n += 1
                    val row =
                        when (r.size) {
                            COUNTRY_COLS -> Row(r[0], r[1], r[2], null, null)
                            CITY_COLS -> Row(r[0], r[1], r[CITY_COUNTRY], r[CITY_REGION], r[CITY_CITY])
                            else -> throw Bad("${n}번째 줄의 칸이 ${r.size}개입니다 — DB-IP 나라 판(3칸) · 도시 판(8칸)이 아닙니다")
                        }
                    val ks = device.keyOf(row.s) ?: throw Bad("${n}번째 줄의 시작 IP 가 IP 형식이 아닙니다")
                    val ke = device.keyOf(row.e) ?: throw Bad("${n}번째 줄의 끝 IP 가 IP 형식이 아닙니다")
                    each(ks, ke, row.country?.ifEmpty { null }, row.region?.ifEmpty { null }, row.city?.ifEmpty { null })
                    if (n % PROGRESS_EVERY == 0L) state.updateAndGet { st -> st.copy(rows = n) }
                }
            }
        }
        // 빈 파일로 새로 만들면 있던 위치가 모두 사라진다
        if (n == 0L) throw Bad("파일에 줄이 하나도 없습니다")
        return n
    }

    private data class Row(
        val s: String,
        val e: String,
        val country: String?,
        val region: String?,
        val city: String?,
    )

    private fun loadNew(
        c: Connection,
        file: Path,
        name: String,
    ): Long {
        c.createStatement().use {
            it.execute("DROP TABLE IF EXISTS ip_geo_new")
            it.execute(SCHEMA.replace("{t}", "ip_geo_new"))
        }
        val n =
            c.prepareStatement("INSERT OR REPLACE INTO ip_geo_new VALUES (?, ?, ?, ?, ?)").use { ps ->
                var pending = 0
                val count =
                    rows(file, name) { s, e, co, re, ci ->
                        bind(ps, s, e, co, re, ci)
                        ps.addBatch()
                        if (++pending >= BATCH) {
                            ps.executeBatch()
                            pending = 0
                        }
                    }
                ps.executeBatch()
                count
            }
        // 다 만든 뒤 한 번에 바꿔 끼운다
        c.createStatement().use {
            it.execute("DROP TABLE IF EXISTS ip_geo")
            it.execute("ALTER TABLE ip_geo_new RENAME TO ip_geo")
        }
        return n
    }

    /** 파일에 있는 구간만 바꾼다 — 겹치는 기존 구간은 겹친 부분만 잘라 낸다 */
    private fun loadUpdate(
        c: Connection,
        file: Path,
        name: String,
    ): Long {
        c.createStatement().use { it.execute(SCHEMA.replace("{t}", "ip_geo")) }
        val prev = c.prepareStatement("SELECT ip_start, ip_end, country, region, city FROM ip_geo WHERE ip_start < ? ORDER BY ip_start DESC LIMIT 1")
        val inside = c.prepareStatement("SELECT ip_start, ip_end, country, region, city FROM ip_geo WHERE ip_start BETWEEN ? AND ?")
        val del = c.prepareStatement("DELETE FROM ip_geo WHERE ip_start BETWEEN ? AND ?")
        val cut = c.prepareStatement("UPDATE ip_geo SET ip_end = ? WHERE ip_start = ?")
        val put = c.prepareStatement("INSERT OR REPLACE INTO ip_geo VALUES (?, ?, ?, ?, ?)")
        try {
            return rows(file, name) { s, e, co, re, ci ->
                // 앞 구간이 새 구간 안으로 들어오면 앞부분만 남기고, 새 구간을 넘으면 뒷부분도 남긴다
                prev.setBytes(1, s)
                prev.executeQuery().use { rs ->
                    if (rs.next() && cmp(rs.getBytes(2), s) >= 0) {
                        val start = rs.getBytes(1)
                        val end = rs.getBytes(2)
                        val tail = Triple(rs.getString(3), rs.getString(4), rs.getString(5))
                        cut.setBytes(1, step(s, -1))
                        cut.setBytes(2, start)
                        cut.executeUpdate()
                        if (cmp(end, e) > 0) {
                            bind(put, step(e, 1), end, tail.first, tail.second, tail.third)
                            put.executeUpdate()
                        }
                    }
                }
                // 새 구간 안에서 시작하는 구간은 지우고, 넘친 뒷부분만 남긴다
                inside.setBytes(1, s)
                inside.setBytes(2, e)
                val tails =
                    inside.executeQuery().use { rs ->
                        buildList { while (rs.next()) if (cmp(rs.getBytes(2), e) > 0) add(listOf(rs.getBytes(2), rs.getString(3), rs.getString(4), rs.getString(5))) }
                    }
                del.setBytes(1, s)
                del.setBytes(2, e)
                del.executeUpdate()
                tails.forEach { t ->
                    bind(put, step(e, 1), t[0] as ByteArray, t[1] as String?, t[2] as String?, t[3] as String?)
                    put.executeUpdate()
                }
                bind(put, s, e, co, re, ci)
                put.executeUpdate()
            }
        } finally {
            listOf(prev, inside, del, cut, put).forEach { it.close() }
        }
    }

    private fun bind(
        ps: java.sql.PreparedStatement,
        s: ByteArray,
        e: ByteArray,
        co: String?,
        re: String?,
        ci: String?,
    ) {
        ps.setBytes(1, s)
        ps.setBytes(2, e)
        ps.setString(3, co)
        ps.setString(4, re)
        ps.setString(5, ci)
    }

    private fun cmp(
        a: ByteArray,
        b: ByteArray,
    ) = java.util.Arrays.compareUnsigned(a, b)

    /** 16바이트 키에 d(±1)를 더한다 */
    private fun step(
        k: ByteArray,
        d: Long,
    ): ByteArray {
        val v = BigInteger(1, k).add(BigInteger.valueOf(d)).toByteArray()
        val out = ByteArray(KEY_SIZE)
        val src = if (v.size > KEY_SIZE) v.copyOfRange(v.size - KEY_SIZE, v.size) else v
        System.arraycopy(src, 0, out, KEY_SIZE - src.size, src.size)
        return out
    }

    /** 원본 파일의 SHA-384 (CNSA 2.0, 2026-12-17 — 전: SHA-256) */
    private fun sha384(file: Path): String {
        val md = MessageDigest.getInstance(backoffice.crypto.CryptoAlgorithm.SHA_384.jca)
        Files.newInputStream(file).use { i ->
            val buf = ByteArray(BUF)
            while (true) {
                val r = i.read(buf)
                if (r < 0) break
                md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun now() =
        OffsetDateTime
            .now(ZoneId.of("Asia/Seoul"))
            .withNano(0)
            .toString()

    companion object {
        const val NEW = "new"
        const val UPDATE = "update"
        private const val MB = 1024L * 1024

        /** 조각 하나 — 업로드 한도(30MB) 안 */
        const val CHUNK_BYTES = 25L * MB

        /** 파일 하나 — 도시 판 CSV 를 풀어서 올려도 들어가게 */
        const val MAX_BYTES = 1024L * MB
        private val NAME = Regex("^dbip-(city|country)-lite-\\d{4}-\\d{2}\\.csv(\\.gz)?$")
        private val CSV = CsvMapper.builder().enable(CsvReadFeature.WRAP_AS_ARRAY).build()
        private const val SCHEMA = "CREATE TABLE IF NOT EXISTS {t} (ip_start BLOB PRIMARY KEY, ip_end BLOB NOT NULL, country TEXT, region TEXT, city TEXT) WITHOUT ROWID"
        private val INDEXES =
            listOf(
                "CREATE INDEX IF NOT EXISTS ip_geo_country ON ip_geo (country)",
                "CREATE INDEX IF NOT EXISTS ip_geo_region ON ip_geo (country, region)",
            )
        private const val COUNTRY_COLS = 3
        private const val CITY_COLS = 8
        private const val CITY_COUNTRY = 3
        private const val CITY_REGION = 4
        private const val CITY_CITY = 5
        private const val BATCH = 50_000
        private const val PROGRESS_EVERY = 100_000L
        private const val KEY_SIZE = 16
        private const val BUF = 1 shl 16
    }
}
