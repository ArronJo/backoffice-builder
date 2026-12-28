package backoffice.server.system

import backoffice.server.account.DeviceInfo
import backoffice.server.web.IpRules
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * IP 차단 묶음 (docs/01. 접근 통제.md §1-9 · §1-10) — 접근 IP 허용 목록과 같은 자리에서 거절한다.
 * 시스템 설정의 IP 차단 스위치가 꺼져 있으면 아래를 모두 보지 않는다 (사용자 결정, 2026-11-30 — 처음 값 꺼짐).
 * 1. 허용(예외, bo_ip_policy ALLOW) 에 걸리면 아래를 보지 않고 통과 — 공격 대응(bo_ip_block) · 허용 목록은 이것과 따로 그대로 본다
 * 2. 해외 IP 차단(시스템 설정 스위치) — 나라가 한국이 아니라고 **확인된** IP
 * 3. 직접 등록한 차단(bo_ip_policy BLOCK) — IP · IP 범위, 또는 IP 위치 DB 의 나라 · 나라 + 지역. 스위치와 상관없이 항상
 * 나라를 모르는 IP(사내 · 사설 · IP 위치 DB 에 없음 · DB 없음)는 2 · 3 의 나라 · 지역 차단에 걸리지 않는다 (사용자 결정, 2026-11-26).
 * 모든 요청이 거치므로 IP 의 위치는 기억하고(최대 [CACHE] 개, 넘으면 비운다), 목록과 IP 위치 DB 의 넣은 기록은 10초마다 다시 읽는다
 */
@Component
class LocationBlock(
    private val settings: SystemSettings,
    private val device: DeviceInfo,
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(LocationBlock::class.java)

    /** 정책 한 줄 — target IP 면 [entry], GEO 면 [country] · [region](빈 문자열이면 나라 전체) */
    data class Rule(
        val id: Long,
        val kind: String,
        val target: String,
        val entry: String,
        val country: String,
        val region: String,
        val memo: String,
        val createdBy: String,
        val createdAt: String,
    ) {
        /** IP 범위 — 화면에 `10.1.0.0 ~ 10.1.255.255 (65,536개)` 처럼 보인다 */
        val range: String? get() = ip?.range

        @get:com.fasterxml.jackson.annotation.JsonIgnore
        val ip: IpRules.Rule? by lazy { if (target == IP) runCatching { IpRules.config(entry) }.getOrNull() else null }

        fun matches(
            addr: String,
            where: () -> Where,
        ): Boolean =
            if (target == IP) {
                ip?.matches(addr) ?: false
            } else {
                val w = where()
                w.country == country && (region.isEmpty() || w.region == region)
            }
    }

    /** IP 의 나라 · 지역 — 모르면 null */
    data class Where(
        val country: String?,
        val region: String?,
    )

    private val places = ConcurrentHashMap<String, Where>()

    /** 지금 기억한 위치가 나온 IP 위치 DB 의 넣은 기록 */
    @Volatile
    private var geo: Map<String, String>? = null

    @Volatile
    private var rules: List<Rule> = emptyList()

    init {
        refresh()
    }

    @Scheduled(fixedDelay = SystemSettings.REFRESH_MILLIS, initialDelay = SystemSettings.REFRESH_MILLIS)
    fun refresh() {
        // 스크립트(scripts/data/import-ip-geo.py)로 IP 위치 DB 를 바꾸면 이 서버에 알림이 오지 않는다 — 넣은 기록이 달라졌으면 기억한 위치를 버린다
        val meta = device.geoMeta()
        if (meta != geo) {
            forget()
            geo = meta
        }
        try {
            rules = load()
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log.warn("IP 차단 정책(bo_ip_policy)을 읽지 못해 마지막으로 읽은 목록을 그대로 쓴다 — {}", e.toString())
        }
    }

    fun load(): List<Rule> =
        jdbc
            .sql("SELECT id, kind, target, entry, country, region, memo, created_by, created_at FROM bo_ip_policy ORDER BY kind DESC, target, country, region, entry")
            .query {
                rs,
                _,
                ->
                Rule(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9))
            }.list()

    /** 막을 IP 인가 — IP 차단 스위치가 꺼져 있으면 아무것도 막지 않는다 */
    fun blocks(ip: String): Boolean = on() && reason(ip, settings.on(SystemSettings.Switch.FOREIGN_BLOCK), rules) != null

    /** IP 차단 묶음이 켜져 있나 */
    fun on(): Boolean = settings.on(SystemSettings.Switch.IP_BLOCK)

    /**
     * 막는 까닭 — 해외 IP 차단이면 [FOREIGN], 직접 등록한 차단이면 그 줄, 막지 않으면 null.
     * 스위치 · 목록을 바꾸기 전에 "바꾸면 지금 이 IP 가 막히나" 를 보려고 [foreignOn] · [list] 를 따로 받는다
     */
    fun reason(
        ip: String,
        foreignOn: Boolean,
        list: List<Rule>,
    ): Any? {
        if (!foreignOn && list.none { it.kind == BLOCK }) return null
        val where = { where(ip) }
        if (list.any { it.kind == ALLOW && it.matches(ip, where) }) return null
        if (foreignOn) {
            val c = where().country
            if (c != null && c != HOME) return FOREIGN
        }
        return list.firstOrNull { it.kind == BLOCK && it.matches(ip, where) }
    }

    fun rules(): List<Rule> = rules

    /** IP 의 나라 · 지역 — 기억한 값을 쓴다 */
    fun where(ip: String): Where {
        if (places.size > CACHE) places.clear()
        return places.computeIfAbsent(ip) { device.place(it).let { p -> Where(p?.country, p?.region) } }
    }

    /** IP 의 나라 — 모르면 null */
    fun country(ip: String): String? = where(ip).country

    /** IP 위치 DB 가 있어 나라를 판단할 수 있나 — 없으면 해외 IP 차단을 켤 수 없고 나라 · 지역 차단을 더할 수 없다 */
    fun ready(): Boolean = device.geoMeta() != null

    /** IP 위치 DB 를 새로 넣으면 기억한 위치를 지운다 */
    fun forget() = places.clear()

    /** 목록을 바꾼 서버는 바로 다시 읽는다 */
    fun changed() = refresh()

    companion object {
        const val HOME = "KR"
        const val FOREIGN = "FOREIGN"
        const val BLOCK = "BLOCK"
        const val ALLOW = "ALLOW"
        const val IP = "IP"
        const val GEO = "GEO"
        private const val CACHE = 10_000
    }
}
