// 생성된 파일 — 고치지 말 것, 정의: definitions/customer.yaml (docs/14. 빌더 구조.md §3-3)
// 바꿀 곳: custom/ 의 확장 파일, 또는 정의 파일을 고치고 ./gradlew generate
package com.snc.backoffice.generated

import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.web.DashboardColumn

/** 목록 한 줄 — 응답의 개인정보 칸은 공통 라이브러리가 가린다 (docs/14. 빌더 구조.md §4-3) */
data class CustomerRow(
    val number: String,
    @Pii(PiiType.NAME_KO) val name: String?,
    @Pii(PiiType.RRN) val rrn: String?,
    val grade: String?,
    val joinedOn: String?,
    val createdBy: String,
    val createdAt: String,
)

data class CustomerDetail(
    val number: String,
    @Pii(PiiType.NAME_KO) val name: String?,
    @Pii(PiiType.RRN) val rrn: String?,
    @Pii(PiiType.PHONE) val phone: String?,
    val grade: String?,
    val joinedOn: String?,
    val vip: Boolean?,
    val limitAmount: String?,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
)

/** 검색 — 기간 · 건수 외의 조건은 정의 파일의 search 칸. 숫자도 문자열로 받는다 (docs/02. API 규칙.md §1-1) */
data class CustomerSearch(
    val grade: String? = null,
    val page: Int = 1,
    val size: Int = 10,
)

data class CustomerCreate(
    @Pii(PiiType.NAME_KO) val name: String? = null,
    @Pii(PiiType.RRN) val rrn: String? = null,
    @Pii(PiiType.PHONE) val phone: String? = null,
    val grade: String? = null,
    val joinedOn: String? = null,
    val vip: Boolean? = null,
    val limitAmount: String? = null,
)

/** 바꿀 칸만 보낸다 — 보내지 않은 칸(null)은 그대로 둔다 */
data class CustomerUpdate(
    val number: String,
    @Pii(PiiType.NAME_KO) val name: String? = null,
    @Pii(PiiType.RRN) val rrn: String? = null,
    @Pii(PiiType.PHONE) val phone: String? = null,
    val grade: String? = null,
    val joinedOn: String? = null,
    val vip: Boolean? = null,
    val limitAmount: String? = null,
)

data class CustomerKey(
    val number: String,
)

/** 지운 대상 — 응답은 DTO 로만 (docs/14. 빌더 구조.md §4-5) */
data class CustomerDeleted(
    val deleted: String,
)

/** 다운로드 — 사유는 반드시 (docs/07. 개인정보 처리.md §3-3) */
data class CustomerDownload(
    val reason: String? = null,
    val grade: String? = null,
)

/** 대시보드 카드 하나 — `count` 는 [count], `recent` 는 [rows] (docs/14. 빌더 구조.md §6-14) */
data class CustomerCard(
    val id: String,
    val type: String,
    val label: String,
    val count: Long?,
    val rows: List<CustomerRow>?,
)

/** 대시보드 카드 묶음 — [columns] 는 최근 목록의 머리글 */
data class CustomerDashboard(
    val cards: List<CustomerCard>,
    val columns: List<DashboardColumn>,
)
