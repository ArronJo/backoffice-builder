package backoffice.server.system

import backoffice.server.account.AccountBatches
import backoffice.server.account.AccountPolicy
import backoffice.server.attachment.UploadType
import backoffice.server.attachment.UploadTypeSettings
import backoffice.server.auth.MinRole
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/** 설정 > 시스템 설정 — primary-owner 만 (docs/16. 화면.md §1-38, 사용자 결정 2026-11-26) */
@RestController
class SystemSettingsController(
    private val settings: SystemSettings,
    private val foreign: LocationBlock,
    private val policy: AccountPolicy,
    private val uploadTypes: UploadTypeSettings,
) {
    data class Item(
        val name: String,
        val enabled: Boolean,
        /** 처음 값 — 화면에 `기본값 꺼짐` 으로 보인다 */
        val defaultEnabled: Boolean,
        val updatedBy: String,
        val updatedAt: String,
    )

    /** 계정 정책 한 값 — 범위는 화면 안내용 사본이다. 판정은 서버 [AccountPolicy.check] (docs/04. 비밀번호.md §3 · docs/06. 사용자 관리.md §2-1) */
    data class PolicyItem(
        val name: String,
        val value: Long,
        val defaultValue: Long,
        val min: Long,
        val max: Long,
        val updatedBy: String,
        val updatedAt: String,
    )

    data class PolicyView(
        val items: List<PolicyItem>,
        /** 장기 미사용 잠금 배치 시각 (Asia/Seoul, 시) — 코드 고정 */
        val dormantLockHour: Int = AccountBatches.DORMANT_LOCK_HOUR,
    )

    /** 계정 정책 저장 — 네 값을 한꺼번에. 서로의 관계(임박 < 주기, 표시 < 잠금)를 함께 판정해야 한다 */
    data class PolicyChange(
        val values: Map<String, String> = emptyMap(),
    )

    /** 첨부 형식 한 줄 (docs/21. 파일 저장.md §4-8) */
    data class UploadTypeItem(
        val key: String,
        val exts: List<String>,
        val group: String,
        val label: String,
        /** 검사 수준 — CONTENT · PICTURE · TEXT · LIST · TYPE */
        val check: String,
        val checkLabel: String,
        val enabled: Boolean,
        val defaultEnabled: Boolean,
        val updatedBy: String,
        val updatedAt: String,
    )

    data class View(
        val items: List<Item>,
        /** 해외 IP 차단을 켤 수 있나 — IP 위치 DB 가 있어야 한다 */
        val geoReady: Boolean,
        val myIp: String,
        /** 지금 접속한 IP 의 나라 — 모르면 null */
        val myCountry: String?,
        val accountPolicy: PolicyView,
        val uploadTypes: List<UploadTypeItem>,
    )

    data class Change(
        val name: String = "",
        val enabled: Boolean = false,
    )

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER])
    @PostMapping("/api/system-settings")
    fun view(req: HttpServletRequest): View {
        val ctx = RequestContext.of(req)
        return View(
            settings.all().map { (s, v) -> Item(s.key, v.enabled, s.defaultOn, v.updatedBy, v.updatedAt) },
            foreign.ready(),
            ctx.clientIp,
            foreign.country(ctx.clientIp),
            PolicyView(policy.all().map { (i, v) -> PolicyItem(i.key, v.value, i.defaultValue, i.min, i.max, v.updatedBy, v.updatedAt) }),
            uploadTypes.all().entries.sortedBy { it.key.group.ordinal }.map { (t, v) ->
                UploadTypeItem(t.key, t.exts, t.group.label, t.label, t.check.name, t.check.label, v.enabled, t.defaultOn, v.updatedBy, v.updatedAt)
            },
        )
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_CHANGE)
    @PostMapping("/api/system-settings/account-policy")
    fun savePolicy(
        @RequestBody body: PolicyChange,
        req: HttpServletRequest,
    ): View {
        val ctx = RequestContext.of(req)
        val next =
            AccountPolicy.Item.entries.associateWith { i ->
                val raw = body.values[i.key] ?: throw ApiException.invalid("${AccountPolicy.label(i)} 값이 없습니다.")
                raw.trim().toLongOrNull() ?: throw ApiException.invalid("${AccountPolicy.label(i)}에는 숫자를 넣으세요.")
            }
        policy.check(next)?.let { throw ApiException.invalid(it) }
        val before = AccountPolicy.Item.entries.associateWith { policy.get(it) }
        ctx.requestBody =
            linkedMapOf(
                "name" to POLICY_NAME,
                "value" to next.entries.joinToString(", ") { (i, n) -> "${i.key}=$n" },
                "before" to before.entries.joinToString(", ") { (i, n) -> "${i.key}=$n" },
            )
        policy.save(next, ctx.actor)
        return view(req)
    }

    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_CHANGE)
    @PostMapping("/api/system-settings/save")
    fun save(
        @RequestBody body: Change,
        req: HttpServletRequest,
    ): View {
        val ctx = RequestContext.of(req)
        val s = SystemSettings.Switch.of(body.name) ?: throw ApiException.invalid("없는 설정입니다.")
        ctx.requestBody = linkedMapOf("name" to s.key, "enabled" to body.enabled.toString(), "before" to settings.on(s).toString())
        if (s == SystemSettings.Switch.IP_BLOCK && body.enabled) {
            // 켜는 사람이 바로 막히지 않게 — 해외 IP 차단 · 직접 등록한 차단 중 하나라도 지금 IP 를 막으면 켜지 않는다
            if (foreign.reason(ctx.clientIp, settings.on(SystemSettings.Switch.FOREIGN_BLOCK), foreign.rules()) != null) {
                throw ApiException.invalid("지금 접속하신 IP(${ctx.clientIp})가 해외 IP 차단 또는 직접 등록한 차단에 걸려 켜면 바로 막힙니다. 먼저 허용 IP 로 더하시거나 차단을 풀고 켜세요.")
            }
        }
        if (s == SystemSettings.Switch.FOREIGN_BLOCK && body.enabled) {
            if (!foreign.ready()) throw ApiException.invalid("IP 위치 DB 가 없어 나라를 판단할 수 없습니다. 설정 > IP 위치 DB 에서 먼저 넣으세요.")
            // 켜는 사람이 바로 막히지 않게 — IP 차단이 켜져 있고, 지금 접속한 IP 가 해외이고 허용 IP 에도 없으면 켜지 않는다
            if (foreign.on() && foreign.reason(ctx.clientIp, true, foreign.rules()) == LocationBlock.FOREIGN) {
                throw ApiException.invalid("지금 접속하신 IP(${ctx.clientIp}, ${foreign.country(ctx.clientIp)})가 해외라 켜면 바로 막힙니다. 먼저 허용 IP 로 더하시거나 국내에서 켜세요.")
            }
        }
        settings.set(s, body.enabled, ctx.actor)
        return view(req)
    }

    /** 첨부 형식 켜기 · 끄기 — 목록([UploadType]) 밖의 형식은 더할 수 없다 (docs/21. 파일 저장.md §4-8) */
    @BackofficeApi(minRole = [MinRole.PRIMARY_OWNER], action = ACTION_CHANGE)
    @PostMapping("/api/system-settings/upload-type")
    fun saveUploadType(
        @RequestBody body: Change,
        req: HttpServletRequest,
    ): View {
        val ctx = RequestContext.of(req)
        val t = UploadType.ofKey(body.name) ?: throw ApiException.invalid("없는 형식입니다.")
        ctx.requestBody = linkedMapOf("name" to UploadTypeSettings.PREFIX + t.key, "enabled" to body.enabled.toString(), "before" to uploadTypes.on(t).toString())
        uploadTypes.set(t, body.enabled, ctx.actor)
        return view(req)
    }

    companion object {
        const val ACTION_CHANGE = "SYSTEM_SETTING_CHANGE"

        /** 감사 로그 요청 칸의 name — 계정 정책 네 값을 한 줄로 */
        const val POLICY_NAME = "account-policy"
    }
}
