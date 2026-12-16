<#include "header.ftl">
package ${pkg}.generated

<#if d.cards?has_content>
import backoffice.server.web.DashboardColumn
</#if>
<#if d.hasPii>
import backoffice.pii.Pii
import backoffice.pii.PiiType
</#if>

<#macro ann f><#if f.pii??>@Pii(PiiType.${f.pii}) </#if></#macro>
/** 목록 한 줄 — 응답의 개인정보 칸은 공통 라이브러리가 가린다 (docs/14. 빌더 구조.md §4-3) */
data class ${d.entity}Row(
    val number: String,
<#list d.listFields as f>
    <@ann f/>val ${f.name}: ${f.kotlinType}?,
</#list>
    val createdBy: String,
    val createdAt: String,
<#if d.hasRich>
    /** 본문 앞부분 글자 — 목록에서 무슨 글인지 보이게 (docs/16. 화면.md §1-35) */
    val excerpt: String?,
</#if>
<#if d.attachments>
    /** 첨부 파일 수 */
    val files: Int,
</#if>
)

data class ${d.entity}Detail(
    val number: String,
<#list d.fields as f>
    <@ann f/>val ${f.name}: ${f.kotlinType}?,
</#list>
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
)

/** 검색 — 기간 · 건수 외의 조건은 정의 파일의 search 칸. 숫자도 문자열로 받는다 (docs/02. API 규칙.md §1-1) */
data class ${d.entity}Search(
<#list d.searchFields as f>
    val ${f.name}: ${f.kotlinType}? = null,
</#list>
    val page: Int = 1,
    val size: Int = 10,
)

data class ${d.entity}Create(
<#list d.inputFields as f>
    <@ann f/>val ${f.name}: ${f.kotlinType}? = null,
</#list>
)

/** 바꿀 칸만 보낸다 — 보내지 않은 칸(null)은 그대로 둔다 */
data class ${d.entity}Update(
    val number: String,
<#list d.inputFields as f>
    <@ann f/>val ${f.name}: ${f.kotlinType}? = null,
</#list>
)

data class ${d.entity}Key(
    val number: String,
)

/** 지운 대상 — 응답은 DTO 로만 (docs/14. 빌더 구조.md §4-5) */
data class ${d.entity}Deleted(
    val deleted: String,
)

/** 다운로드 — 사유는 반드시 (docs/07. 개인정보 처리.md §3-3) */
data class ${d.entity}Download(
    val reason: String? = null,
<#list d.searchFields as f>
    val ${f.name}: ${f.kotlinType}? = null,
</#list>
)
<#if d.cards?has_content>

/** 대시보드 카드 하나 — `count` 는 [count], `recent` 는 [rows] (docs/14. 빌더 구조.md §6-14) */
data class ${d.entity}Card(
    val id: String,
    val type: String,
    val label: String,
    val count: Long?,
    val rows: List<${d.entity}Row>?,
)

/** 대시보드 카드 묶음 — [columns] 는 최근 목록의 머리글 */
data class ${d.entity}Dashboard(
    val cards: List<${d.entity}Card>,
    val columns: List<DashboardColumn>,
)
</#if>
