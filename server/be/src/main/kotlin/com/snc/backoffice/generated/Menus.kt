// 생성된 파일 — 고치지 말 것, 정의: definitions/board.yaml · definitions/customer.yaml (docs/14. 빌더 구조.md §3-3)
package com.snc.backoffice.generated

import backoffice.server.auth.MinRole
import backoffice.server.web.Menu
import backoffice.server.web.MenuCatalog
import org.springframework.stereotype.Component

/** 업무 메뉴 — 쓸 수 있는 기능이 하나라도 있으면 보인다 (docs/14. 빌더 구조.md §6-5) */
@Component
class Menus : MenuCatalog {
    override fun menus() =
        listOf(
            Menu(
                "board",
                "게시판",
                30,
                mapOf(
                    "list" to Menu.Feature(MinRole.USER, false),
                    "detail" to Menu.Feature(MinRole.USER, false),
                    "create" to Menu.Feature(MinRole.OWNER, false),
                    "update" to Menu.Feature(MinRole.OWNER, false),
                    "delete" to Menu.Feature(MinRole.OWNER, false),
                ),
                dashboard = true,
            ),
            Menu(
                "customer",
                "고객 관리",
                10,
                mapOf(
                    "list" to Menu.Feature(MinRole.USER, false),
                    "detail" to Menu.Feature(MinRole.USER, false),
                    "create" to Menu.Feature(MinRole.OWNER, false),
                    "update" to Menu.Feature(MinRole.OWNER, false),
                    "delete" to Menu.Feature(MinRole.OWNER, true),
                    "download" to Menu.Feature(MinRole.OWNER, false),
                ),
                dashboard = true,
            ),
        )
}
