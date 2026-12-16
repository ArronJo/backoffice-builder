package backoffice.server.dashboard

import backoffice.server.auth.MinRole
import backoffice.server.auth.Role
import backoffice.server.db.DbTime
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 고를 수 있는 아바타 — 이름은 여기에만 적는다 (docs/16. 화면.md §1-6). 화면은 대시보드 응답의 `avatars` 로 받는다.
 * 색 이름은 화면(@backoffice/fe avatars.tsx)이 정한 이름 있는 색 — Fluent UI 시절 이름을 그대로 쓴다, `animal-` · `object-` 는 동물 · 사물 그림(이모지)이다 — 이 셋은 누구나 고른다. `po-` 는 `primary-owner` 만 고를 수 있는 그림이다.
 */
object Avatars {
    val COLORS = listOf("navy", "teal", "forest", "pumpkin", "cranberry", "purple", "steel", "gold")
    val ANIMALS =
        listOf(
            "animal-cat",
            "animal-dog",
            "animal-rabbit",
            "animal-turtle",
            "animal-paw",
            "animal-fox",
            "animal-bear",
            "animal-panda",
            "animal-koala",
            "animal-tiger",
            "animal-lion",
            "animal-cow",
            "animal-pig",
            "animal-frog",
            "animal-monkey",
            "animal-chick",
            "animal-penguin",
            "animal-owl",
            "animal-whale",
            "animal-hamster",
        )
    val OBJECTS =
        listOf(
            "object-rocket",
            "object-star",
            "object-bulb",
            "object-books",
            "object-coffee",
            "object-camera",
            "object-guitar",
            "object-airplane",
            "object-car",
            "object-bicycle",
            "object-globe",
            "object-trophy",
            "object-gift",
            "object-umbrella",
            "object-key",
            "object-clover",
            "object-sun",
            "object-moon",
            "object-gem",
            "object-balloon",
        )
    val PRIMARY_OWNER_ONLY = listOf("po-1", "po-2")

    fun choices(role: Role?): List<String> = if (role == Role.PRIMARY_OWNER) COLORS + ANIMALS + OBJECTS + PRIMARY_OWNER_ONLY else COLORS + ANIMALS + OBJECTS

    fun allowed(
        avatar: String,
        role: Role?,
    ): Boolean = avatar in choices(role)
}

/** 화면 개인 설정 — 지금은 아바타 하나 */
@RestController
class SettingsController(
    private val jdbc: JdbcClient,
) {
    data class AvatarRequest(
        val avatar: String = "",
    )

    data class AvatarResult(
        val avatar: String,
    )

    /** 저장한 아바타 — 지금 등급으로 고를 수 없는 값(등급이 바뀐 경우)이면 없는 것으로 본다 */
    fun avatarOf(
        loginId: String,
        role: Role?,
    ): String? =
        jdbc
            .sql("SELECT avatar FROM bo_user_pref WHERE login_id = ?")
            .param(loginId)
            .query(String::class.java)
            .optional()
            .orElse(null)
            ?.takeIf { Avatars.allowed(it, role) }

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/api/settings/avatar")
    fun avatar(
        @RequestBody body: AvatarRequest,
        req: HttpServletRequest,
    ): AvatarResult {
        val ctx = RequestContext.of(req)
        val loginId = ctx.sessionInfo!!.loginId
        if (body.avatar in Avatars.PRIMARY_OWNER_ONLY && ctx.role != Role.PRIMARY_OWNER) throw ApiException.denied("primary-owner 만 고를 수 있는 아바타입니다.")
        if (!Avatars.allowed(body.avatar, ctx.role)) throw ApiException.invalid("고를 수 없는 아바타입니다.")
        jdbc
            .sql(
                "INSERT INTO bo_user_pref (login_id, avatar, updated_at) VALUES (?, ?, ${DbTime.NOW}) " +
                    "ON CONFLICT(login_id) DO UPDATE SET avatar = excluded.avatar, updated_at = excluded.updated_at",
            ).param(loginId)
            .param(body.avatar)
            .update()
        return AvatarResult(body.avatar)
    }
}
