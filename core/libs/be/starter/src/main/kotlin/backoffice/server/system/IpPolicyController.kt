package backoffice.server.system

import backoffice.server.account.DeviceInfo
import backoffice.server.auth.MinRole
import backoffice.server.db.DbTime
import backoffice.server.db.args
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.IpRules
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 시스템 설정 > IP 차단 — 직접 등록하는 차단 · 허용(예외). primary-owner 만 (docs/01. 접근 통제.md §1-10, 사용자 결정 2026-11-26).
 * 나라 · 지역은 IP 위치 DB 에 있는 값만 받는다 — 오타로 아무것도 막지 못하는 줄이 생기지 않게.
 * 바꾸면 지금 접속한 사람이 막히는 변경은 받지 않는다(차단 더하기 · 허용 빼기).
 */
@RestController
class IpPolicyController(
    private val jdbc: JdbcClient,
    private val location: LocationBlock,
    private val settings: SystemSettings,
    private val device: DeviceInfo,
) {
    data class ListResult(
        val rules: List<LocationBlock.Rule>,
        /** 고를 수 있는 나라 — IP 위치 DB 의 값 */
        val countries: List<String>,
        val geoReady: Boolean,
        /** IP 차단 묶음 전체 스위치 — 꺼져 있으면 아래 목록 · 해외 IP 차단이 적용되지 않는다 */
        val ipBlock: Boolean,
        val foreignBlock: Boolean,
        val myIp: String,
        val myCountry: String?,
        val myRegion: String?,
    )

    data class CountryRequest(
        val country: String = "",
    )

    data class AddRequest(
        val kind: String = "",
        val target: String = "",
        val entry: String = "",
        val country: String = "",
        val region: String = "",
        val memo: String = "",
    )

    data class IdRequest(
        val id: String = "",
    )

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/api/ip-policy/list")
    fun list(req: HttpServletRequest): ListResult {
        val ctx = RequestContext.of(req)
        val w = location.where(ctx.clientIp)
        return ListResult(location.load(), device.countries(), location.ready(), location.on(), settings.on(SystemSettings.Switch.FOREIGN_BLOCK), ctx.clientIp, w.country, w.region)
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/api/ip-policy/regions")
    fun regions(
        @RequestBody body: CountryRequest,
    ): List<String> = device.regions(body.country.trim().uppercase())

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_ADD)
    @PostMapping("/api/ip-policy/add")
    fun add(
        @RequestBody body: AddRequest,
        req: HttpServletRequest,
    ): ListResult {
        val ctx = RequestContext.of(req)
        val kind = body.kind.trim().uppercase()
        val target = body.target.trim().uppercase()
        val memo = body.memo.trim()
        checkKind(kind, target)
        val (entry, country, region) = if (target == LocationBlock.IP) Triple(ipEntry(body.entry), "", "") else geo(body.country, body.region)
        ctx.requestBody = linkedMapOf("kind" to kind, "target" to target, "entry" to entry, "country" to country, "region" to region, "memo" to memo)
        if (!backoffice.server.web.Visible
                .has(memo) || memo.codePointCount(0, memo.length) > MAX_MEMO
        ) {
            throw ApiException.invalid("사유를 1 ~ ${MAX_MEMO}자로 입력하세요.")
        }
        // 더하는 사람이 바로 막히지 않게 — IP 차단이 꺼져 있으면 켤 때 본다
        if (kind == LocationBlock.BLOCK && location.on()) {
            val next = location.load() + LocationBlock.Rule(0, kind, target, entry, country, region, "", "", "")
            if (location.reason(ctx.clientIp, settings.on(SystemSettings.Switch.FOREIGN_BLOCK), next) != null) {
                throw ApiException.invalid("지금 접속하신 IP(${ctx.clientIp})가 이 차단에 걸려 바로 막힙니다. 먼저 허용 IP 로 더하시거나 다른 위치에서 더하세요.")
            }
        }
        try {
            jdbc
                .sql("INSERT INTO bo_ip_policy (kind, target, entry, country, region, memo, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ${DbTime.NOW})")
                .args(kind, target, entry, country, region, memo, ctx.actor)
                .update()
        } catch (_: DataIntegrityViolationException) {
            throw ApiException.invalid("이미 목록에 있습니다.")
        }
        location.changed()
        return list(req)
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_DELETE)
    @PostMapping("/api/ip-policy/delete")
    fun delete(
        @RequestBody body: IdRequest,
        req: HttpServletRequest,
    ): ListResult {
        val ctx = RequestContext.of(req)
        val id = body.id.toLongOrNull() ?: throw ApiException.invalid("번호가 올바르지 않습니다.")
        val all = location.load()
        val row = all.firstOrNull { it.id == id } ?: throw ApiException.notFound()
        ctx.requestBody = linkedMapOf("id" to id.toString(), "kind" to row.kind, "target" to row.target, "entry" to row.entry, "country" to row.country, "region" to row.region)
        // 허용을 빼면 지금 접속한 사람이 막히는가
        if (row.kind == LocationBlock.ALLOW && location.on() && location.reason(ctx.clientIp, settings.on(SystemSettings.Switch.FOREIGN_BLOCK), all - row) != null) {
            throw ApiException.invalid("이 허용을 빼면 지금 접속하신 IP(${ctx.clientIp})가 바로 막힙니다. 다른 위치에서 빼세요.")
        }
        jdbc.sql("DELETE FROM bo_ip_policy WHERE id = ?").args(id).update()
        location.changed()
        return list(req)
    }

    private fun checkKind(
        kind: String,
        target: String,
    ) {
        if (kind != LocationBlock.BLOCK && kind != LocationBlock.ALLOW) throw ApiException.invalid("차단 또는 허용을 고르세요.")
        if (target != LocationBlock.IP && target != LocationBlock.GEO) throw ApiException.invalid("IP 또는 나라 · 지역을 고르세요.")
        if (kind == LocationBlock.ALLOW && target != LocationBlock.IP) throw ApiException.invalid("허용은 IP 또는 IP 범위로만 더합니다.")
    }

    /** IP 하나 또는 CIDR — 너무 넓은 범위는 받지 않는다(IpRules.screen) */
    private fun ipEntry(raw: String): String =
        try {
            IpRules.screen(raw).entry
        } catch (e: IpRules.Invalid) {
            throw ApiException.invalid(e.message ?: "IP 주소 형식이 아닙니다.").apply { initCause(e) }
        }

    /** 나라 · 지역 — IP 위치 DB 에 있는 값만 */
    private fun geo(
        rawCountry: String,
        rawRegion: String,
    ): Triple<String, String, String> {
        val country = rawCountry.trim().uppercase()
        val region = rawRegion.trim()
        if (!location.ready()) throw ApiException.invalid("IP 위치 DB 가 없어 나라 · 지역으로 막을 수 없습니다. 설정 > IP 위치 DB 에서 먼저 넣으세요.")
        if (country !in device.countries()) throw ApiException.invalid("IP 위치 DB 에 없는 나라입니다. 목록에서 고르세요.")
        if (region.isNotEmpty() && region !in device.regions(country)) throw ApiException.invalid("IP 위치 DB 에 없는 지역입니다. 목록에서 고르세요.")
        return Triple("", country, region)
    }

    companion object {
        const val ACTION_ADD = "IP_POLICY_ADD"
        const val ACTION_DELETE = "IP_POLICY_DELETE"
        private const val MAX_MEMO = 200
    }
}
