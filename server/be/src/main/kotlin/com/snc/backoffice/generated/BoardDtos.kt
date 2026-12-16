// 생성된 파일 — 고치지 말 것, 정의: definitions/board.yaml (docs/14. 빌더 구조.md §3-3)
// 바꿀 곳: custom/ 의 확장 파일, 또는 정의 파일을 고치고 ./gradlew generate
package com.snc.backoffice.generated

import backoffice.server.web.DashboardColumn

/** 목록 한 줄 — 응답의 개인정보 칸은 공통 라이브러리가 가린다 (docs/14. 빌더 구조.md §4-3) */
data class BoardRow(
    val number: String,
    val title: String?,
    val createdBy: String,
    val createdAt: String,
    /** 본문 앞부분 글자 — 목록에서 무슨 글인지 보이게 (docs/16. 화면.md §1-35) */
    val excerpt: String?,
    /** 첨부 파일 수 */
    val files: Int,
)

data class BoardDetail(
    val number: String,
    val title: String?,
    val content: String?,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
)

/** 검색 — 기간 · 건수 외의 조건은 정의 파일의 search 칸. 숫자도 문자열로 받는다 (docs/02. API 규칙.md §1-1) */
data class BoardSearch(
    val title: String? = null,
    val page: Int = 1,
    val size: Int = 10,
)

data class BoardCreate(
    val title: String? = null,
    val content: String? = null,
)

/** 바꿀 칸만 보낸다 — 보내지 않은 칸(null)은 그대로 둔다 */
data class BoardUpdate(
    val number: String,
    val title: String? = null,
    val content: String? = null,
)

data class BoardKey(
    val number: String,
)

/** 지운 대상 — 응답은 DTO 로만 (docs/14. 빌더 구조.md §4-5) */
data class BoardDeleted(
    val deleted: String,
)

/** 다운로드 — 사유는 반드시 (docs/07. 개인정보 처리.md §3-3) */
data class BoardDownload(
    val reason: String? = null,
    val title: String? = null,
)

/** 대시보드 카드 하나 — `count` 는 [count], `recent` 는 [rows] (docs/14. 빌더 구조.md §6-14) */
data class BoardCard(
    val id: String,
    val type: String,
    val label: String,
    val count: Long?,
    val rows: List<BoardRow>?,
)

/** 대시보드 카드 묶음 — [columns] 는 최근 목록의 머리글 */
data class BoardDashboard(
    val cards: List<BoardCard>,
    val columns: List<DashboardColumn>,
)
