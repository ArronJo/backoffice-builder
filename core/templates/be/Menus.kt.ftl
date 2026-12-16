// 생성된 파일 — 고치지 말 것, 정의: <#list defs as d>${d.file}<#sep> · </#sep></#list> (docs/14. 빌더 구조.md §3-3)
package ${pkg}.generated

import backoffice.server.auth.MinRole
import backoffice.server.web.Menu
import backoffice.server.web.MenuCatalog
import org.springframework.stereotype.Component

/** 업무 메뉴 — 쓸 수 있는 기능이 하나라도 있으면 보인다 (docs/14. 빌더 구조.md §6-5) */
@Component
class Menus : MenuCatalog {
    override fun menus() =
        listOf(
<#list defs as d>
            Menu(
                "${d.menuId}",
                "${d.menuName}",
                ${d.order},
                mapOf(
<#list d.features as f>
                    "${f.name}" to Menu.Feature(MinRole.${f.minRole}, ${f.approval?c}),
</#list>
                ),
<#if d.cards?has_content>
                dashboard = true,
</#if>
            ),
</#list>
        )
}
