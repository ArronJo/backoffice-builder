package backoffice.server.dashboard

import backoffice.server.auth.MinRole
import backoffice.server.db.DbTime
import backoffice.server.web.ApiException
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue

/**
 * 대시보드 꾸미기 (docs/16. 화면.md §2-8) — 카드 순서 · 보이기만 저장한다. 크기는 바꾸지 않는다.
 * 무엇을 보여 줄지는 언제나 서버의 권한이 정한다 — 저장한 목록에 권한 밖의 카드가 있어도 화면에 나오지 않는다.
 * 저장하지 않았으면 등급별 기본 구성이다. 계정을 지우면 함께 지운다 ([backoffice.server.account.Accounts.delete])
 */
@RestController
class DashboardLayout(
    private val jdbc: JdbcClient,
) {
    data class Item(
        val id: String = "",
        val visible: Boolean = true,
    )

    data class SaveRequest(
        val cards: List<Item> = emptyList(),
    )

    data class Saved(
        val cards: List<Item>,
    )

    private val json = JsonMapper.builder().build()

    /** 저장한 배치 — 없으면 null(기본 구성) */
    fun of(loginId: String): List<Item>? =
        jdbc
            .sql("SELECT cards FROM bo_dashboard_layout WHERE login_id = ?")
            .param(loginId)
            .query(String::class.java)
            .optional()
            .orElse(null)
            ?.let { runCatching { json.readValue<List<Item>>(it) }.getOrNull() }

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/api/dashboard/layout/save")
    fun save(
        @RequestBody body: SaveRequest,
        req: HttpServletRequest,
    ): Saved {
        val cards = body.cards
        if (cards.size > MAX_CARDS) throw ApiException.invalid("카드는 ${MAX_CARDS}개까지 저장할 수 있습니다.")
        if (cards.any { !ID.matches(it.id) }) throw ApiException.invalid("카드 이름이 올바르지 않습니다.")
        if (cards.map { it.id }.distinct().size != cards.size) throw ApiException.invalid("같은 카드가 두 번 있습니다.")
        jdbc
            .sql(
                "INSERT INTO bo_dashboard_layout (login_id, cards, updated_at) VALUES (?, ?, ${DbTime.NOW}) " +
                    "ON CONFLICT(login_id) DO UPDATE SET cards = excluded.cards, updated_at = excluded.updated_at",
            ).params(loginId(req), json.writeValueAsString(cards))
            .update()
        return Saved(cards)
    }

    /** 기본값으로 되돌리기 — 저장한 배치를 지운다 */
    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/api/dashboard/layout/reset")
    fun reset(req: HttpServletRequest): Saved {
        jdbc.sql("DELETE FROM bo_dashboard_layout WHERE login_id = ?").param(loginId(req)).update()
        return Saved(emptyList())
    }

    private fun loginId(req: HttpServletRequest) = RequestContext.of(req).sessionInfo!!.loginId

    private companion object {
        const val MAX_CARDS = 100

        /** 카드 이름 — 공통 카드(`alerts`) · 업무 카드(`menu:customer:0`) */
        val ID = Regex("^[a-z][a-z0-9-]{0,39}(:[a-z0-9-]{1,40}){0,2}$")
    }
}
