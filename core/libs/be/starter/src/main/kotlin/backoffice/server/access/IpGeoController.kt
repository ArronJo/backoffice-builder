package backoffice.server.access

import backoffice.server.account.DeviceInfo
import backoffice.server.auth.MinRole
import backoffice.server.auth.Role
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Page
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.nio.file.Files

/**
 * 설정 > IP 위치 DB — 넣은 기록 · 구간 목록(IP 를 주면 그 IP 가 든 구간부터) (docs/06. 사용자 관리.md §4-7 · docs/16. 화면.md §1-30). 읽기만 한다.
 * 넣는 것은 scripts/data/fetch-db-ip.sh · scripts/data/import-ip-geo.py 다.
 */
@RestController
class IpGeoController(
    private val device: DeviceInfo,
    private val loader: IpGeoLoader,
) {
    data class Info(
        val path: String,
        val exists: Boolean,
        val bytes: Long?,
        /** import-ip-geo.py · 화면 업로드가 남긴 기록 — source · sha384(2026-12-17 전 기록은 sha256) · mode · rows_in_file · imported_at (· imported_by) */
        val meta: Map<String, String>?,
        /** 업로드로 넣을 수 있는가 — primary-owner 만 */
        val canLoad: Boolean,
        val chunkBytes: Long,
        val maxBytes: Long,
    )

    data class BeginRequest(
        val name: String = "",
        val size: Long = 0,
    )

    data class BeginResult(
        val id: String,
    )

    data class FinishRequest(
        val id: String = "",
        val mode: String = "",
    )

    data class Done(
        val message: String,
    )

    data class RangesRequest(
        /** 이 IP 가 든 구간부터. 비우면 처음부터. 앞뒤 공백 · 끝의 점은 뗀다 */
        val from: String = "",
        /** 나라 코드(KR) · 지역(Seoul) · 도시(들어 있으면). 지역 · 도시는 나라를 고른 뒤에만 */
        val country: String = "",
        val region: String = "",
        val city: String = "",
        val size: Int = DEFAULT_SIZE,
    )

    data class RangesResult(
        val rows: List<DeviceInfo.Range>,
        /** 다음 쪽을 시작할 IP — 마지막 쪽이면 null */
        val next: String?,
        /** from 이 든 구간의 시작 IP — 화면이 그 줄을 강조한다. from 이 없거나 든 구간이 없으면 null */
        val hit: String?,
    )

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/ip-geo/info")
    fun info(req: HttpServletRequest): Info {
        val p = device.geoDb
        val exists = Files.isRegularFile(p)
        val po = RequestContext.of(req).role == Role.PRIMARY_OWNER
        return Info(p.toString(), exists, if (exists) Files.size(p) else null, device.geoMeta(), po, IpGeoLoader.CHUNK_BYTES, IpGeoLoader.MAX_BYTES)
    }

    /** 업로드 열기 — DB-IP Lite CSV 이름 · 크기만 받는다 (docs/06. 사용자 관리.md §4-7-1) */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/api/ip-geo/load/begin")
    fun begin(
        @RequestBody body: BeginRequest,
        req: HttpServletRequest,
    ): BeginResult = BeginResult(loader.begin(body.name, body.size, RequestContext.of(req).actor))

    /** 조각 하나 (25MB 아래, 순서대로) — 업로드 한도를 넘지 않게 나눠 받는다 */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/api/ip-geo/load/chunk")
    fun chunk(
        @RequestParam id: String,
        @RequestParam index: Int,
        @RequestParam file: MultipartFile,
        req: HttpServletRequest,
    ): Done {
        RequestContext.of(req).requestBody = linkedMapOf("id" to id, "index" to index.toString(), "size" to file.size.toString())
        file.inputStream.use { loader.chunk(id, index, file.size, it) }
        return Done("받았습니다.")
    }

    /** 다 받았으면 넣기 시작 — 새로 만들기(new) · UPDATE(update). 넣는 것은 뒤에서 돌고 화면은 상태를 읽는다 */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_LOAD)
    @PostMapping("/api/ip-geo/load/finish")
    fun finish(
        @RequestBody body: FinishRequest,
        req: HttpServletRequest,
    ): Done {
        val ctx = RequestContext.of(req)
        val (name, sha) = loader.finish(body.id, body.mode)
        ctx.requestBody = linkedMapOf("source" to name, "sha384" to sha, "mode" to body.mode)
        return Done("다 받았습니다. 넣는 중입니다 — 도시 판은 1분 안팎 걸립니다.")
    }

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/ip-geo/load/status")
    fun status(): IpGeoLoader.Status = loader.status()

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/ip-geo/ranges")
    fun ranges(
        @RequestBody body: RangesRequest,
    ): RangesResult {
        Page.checkSize(body.size)
        val from = device.clean(body.from)
        if (from.length > MAX_IP) throw ApiException.invalid("IP 형식이 아닙니다.")
        if (from.isNotEmpty() && device.keyOf(from) == null) throw ApiException.invalid("IP 형식이 아닙니다 — 예: 211.234.10.10")
        val country =
            body.country
                .trim()
                .uppercase()
                .ifEmpty { null }
        if (country != null && !COUNTRY.matches(country)) throw ApiException.invalid("나라는 두 글자 코드로 고르세요.")
        val region =
            body.region
                .trim()
                .take(MAX_NAME)
                .ifEmpty { null }
        val city =
            body.city
                .trim()
                .take(MAX_NAME)
                .ifEmpty { null }
        if (country == null && (region != null || city != null)) throw ApiException.invalid("지역 · 도시는 나라를 고른 뒤에 찾을 수 있습니다.")
        val filter = DeviceInfo.Filter(country, region, city)
        // IP 를 주면 그 IP 가 든 구간부터 — 찾기와 목록을 한 칸으로 (docs/16. 화면.md §1-30)
        val found = if (from.isEmpty()) null else device.range(from)
        val hit =
            found
                ?.takeIf { f ->
                    (country == null || f.country == country) && (region == null || f.region == region) &&
                        (city == null || f.city?.contains(city, ignoreCase = true) == true)
                }?.start
        // 한 줄 더 읽어 다음 쪽이 있는지 본다
        val rows = device.ranges(found?.start ?: from, body.size + 1, filter)
        return RangesResult(rows.take(body.size), rows.getOrNull(body.size)?.start, hit)
    }

    data class RegionsRequest(
        val country: String = "",
    )

    /** 검색 칸의 고르기 목록 — 나라 코드들, 나라를 주면 그 나라의 지역들 */
    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/ip-geo/options")
    fun options(
        @RequestBody body: RegionsRequest,
    ): List<String> {
        val country =
            body.country
                .trim()
                .uppercase()
                .ifEmpty { null }
        if (country != null && !COUNTRY.matches(country)) throw ApiException.invalid("나라는 두 글자 코드로 고르세요.")
        return device.distinct(country)
    }

    companion object {
        const val ACTION_LOAD = "IP_GEO_LOAD"
        private const val DEFAULT_SIZE = 10
        private const val MAX_IP = 45
        private const val MAX_NAME = 100
        private val COUNTRY = Regex("^[A-Z]{2}$")
    }
}
