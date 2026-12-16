<#include "header.ftl">
package ${pkg}.generated

<#if d.has("download") && d.hasPii>
import backoffice.pii.PiiType
</#if>
<#if d.attachments>
import backoffice.server.attachment.AttachmentDownload
import backoffice.server.attachment.AttachmentKey
import backoffice.server.attachment.AttachmentRef
import backoffice.server.attachment.AttachmentRow
import backoffice.server.attachment.Attachments
</#if>
import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.business.BusinessNumbers
<#if d.has("download")>
import backoffice.server.pii.Downloads
</#if>
<#if d.hasPii && (d.has("list") || d.has("detail"))>
import backoffice.server.pii.PiiScreen
</#if>
import backoffice.server.web.BackofficeApi
<#if d.cards?has_content>
import backoffice.server.web.DashboardColumn
</#if>
<#if d.has("list")>
import backoffice.server.web.Page
</#if>
import jakarta.persistence.criteria.Predicate
import jakarta.servlet.http.HttpServletRequest
<#if d.has("list")>
import org.springframework.data.domain.PageRequest
</#if>
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
<#if d.attachments && !d.has("download")>
import org.springframework.http.ResponseEntity
</#if>
<#if d.has("download")>
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
</#if>
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
<#if d.attachments>
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.multipart.MultipartFile
</#if>

<#macro api name><#assign f = d.feature(name)>@BackofficeApi(minRole = [MinRole.${f.minRole}]<#if f.approval>, approval = "${d.menuId}.${name}"</#if><#if name == "download">, action = "FILE_DOWNLOAD"</#if>)</#macro>
<#macro find key><#if d.scoped>repo.findByNumberAnd${d.scopeField.upper}(${key}, scope(req))<#else>repo.findByNumber(${key})</#if></#macro>
<#macro query><#if d.scoped>scopedSpec(s, req)<#else>spec(s)</#if></#macro>
<#macro fileApi name action><#assign f = d.feature(name)>@BackofficeApi(minRole = [MinRole.${f.minRole}]<#if f.approval>, approval = "${d.menuId}.${name}"</#if><#if action != "">, action = "${action}"</#if>)</#macro>
<#macro checks prefix><#list d.inputFields?filter(x -> !x.rich) as f>
        Business.check("${f.label}", ${prefix}.${f.name}, required = ${f.required?c}, maxLength = ${f.maxLength}, type = Business.Type.${f.businessType})
<#if f.hasOptions>
        Business.checkOption("${f.label}", ${prefix}.${f.name}, setOf(<#list f.options as o>"${o.value}"<#sep>, </#sep></#list>), multiple = ${f.multiple?c})
</#if>
</#list></#macro>
/**
 * ${d.menuName} API — 기능마다 가장 낮은 역할 하나 (docs/14. 빌더 구조.md §6). 정의에 없는 기능은 만들지 않는다 (§6-4).
 * 감사 로그 · 응답 마스킹 · 개인정보 암호화는 공통 라이브러리가 지나가며 건다 (§4) — 여기서 부르지 않는다.
 * 확장은 custom/${d.entity}Controller.kt 에서 메서드를 덮어쓴다 (§3-2).
 */
abstract class ${d.entity}ControllerBase(
    protected val repo: ${d.entity}Repository,
) {
    @Autowired
    protected lateinit var numbers: BusinessNumbers

<#if d.has("list")>
    <@api "list"/>
<#if d.hasPii>
    @PiiScreen("${d.menuId}")
</#if>
    @PostMapping("/api/${d.menuId}/list")
    open fun list(
        @RequestBody s: ${d.entity}Search,
<#if d.scoped>
        req: HttpServletRequest,
</#if>
    ): Page<${d.entity}Row> {
        val page = repo.findAll(<@query/>, PageRequest.of(Page.check(s.page, s.size) - 1, s.size, Sort.by(Sort.Direction.DESC, "id")))
<#if d.attachments>
        // 첨부 수는 한 번에 센다 — 줄마다 묻지 않는다
        val files = attachments.counts("${d.menuId}", page.content.map { it.number })
        return Page(page.content.map { row(it, files[it.number] ?: 0) }, s.page.coerceAtLeast(1), s.size, page.totalElements.toInt())
<#else>
        return Page(page.content.map { row(it) }, s.page.coerceAtLeast(1), s.size, page.totalElements.toInt())
</#if>
    }

</#if>
<#if d.cards?has_content>
    /** 대시보드 카드 — 목록과 같은 권한 · 데이터 범위 · 개인정보 가리기. 조건은 정의 파일에 적은 같은 값 비교뿐이다 (docs/14. 빌더 구조.md §6-14) */
    <@api "list"/>
<#if d.hasPii>
    @PiiScreen("${d.menuId}")
</#if>
    @PostMapping("/api/${d.menuId}/dashboard")
    open fun dashboard(<#if d.scoped>req: HttpServletRequest</#if>): ${d.entity}Dashboard {
        val base = <#if d.scoped>scopedSpec(${d.entity}Search(), req)<#else>spec(${d.entity}Search())</#if>
        val cards =
            listOf(
<#list d.cards as c>
<#if c.type == "count">
                ${d.entity}Card("menu:${d.menuId}:${c?index}", "count", "${c.label}", repo.count(base<#list c.where as w>.and(same("${w.field}", <#if w.bool>${w.value}<#else>"${w.value}"</#if>))</#list>), null),
<#else>
                ${d.entity}Card("menu:${d.menuId}:${c?index}", "recent", "${c.label}", null, recent(base, ${c.size})),
</#if>
</#list>
            )
        return ${d.entity}Dashboard(cards, listOf(<#list d.listFields as f>DashboardColumn("${f.name}", "${f.label}")<#sep>, </#sep></#list>))
    }

<#if d.cards?filter(c -> c.where?has_content)?has_content>
    private fun same(
        field: String,
        value: Any,
    ): Specification<${d.entity}> = Specification { root, _, cb -> cb.equal(root.get<Any>(field), value) }

</#if>
<#if d.cards?filter(c -> c.type == "recent")?has_content>
    private fun recent(
        base: Specification<${d.entity}>,
        size: Int,
    ): List<${d.entity}Row> {
        val rows = repo.findAll(base, PageRequest.of(0, size, Sort.by(Sort.Direction.DESC, "id"))).content
<#if d.attachments>
        val files = attachments.counts("${d.menuId}", rows.map { it.number })
        return rows.map { row(it, files[it.number] ?: 0) }
<#else>
        return rows.map { row(it) }
</#if>
    }

</#if>
</#if>
<#if d.has("detail")>
    <@api "detail"/>
<#if d.hasPii>
    @PiiScreen("${d.menuId}")
</#if>
    @PostMapping("/api/${d.menuId}/detail")
    open fun detail(
        @RequestBody k: ${d.entity}Key,
<#if d.scoped>
        req: HttpServletRequest,
</#if>
    ): ${d.entity}Detail = detail(<@find "k.number"/> ?: Business.notFound())

</#if>
<#if d.has("create")>
    <@api "create"/>
    @PostMapping("/api/${d.menuId}/create")
    open fun create(
        @RequestBody c: ${d.entity}Create,
        req: HttpServletRequest,
    ): ${d.entity}Detail {
<@checks "c"/>
        val now = Business.now()
        val e =
            ${d.entity}(
                number = numbers.next("${d.numberPrefix}", "${d.table}"),
<#list d.fields as f>
                ${f.name} = <#if d.scoped && f.name == d.scopeField.name>scope(req)<#elseif f.rich>Business.richText("${f.label}", c.${f.name}, ${f.required?c}, emptySet())<#else>c.${f.name}</#if>,
</#list>
                createdAt = now,
                createdBy = Business.actor(req),
                updatedAt = now,
                updatedBy = Business.actor(req),
            )
        return detail(repo.save(e))
    }

</#if>
<#if d.has("update")>
    <@api "update"/>
    @PostMapping("/api/${d.menuId}/update")
    open fun update(
        @RequestBody u: ${d.entity}Update,
        req: HttpServletRequest,
    ): ${d.entity}Detail {
        val e = <@find "u.number"/> ?: Business.notFound()
<#list d.inputFields as f>
        if (u.${f.name} != null) {
<#if f.rich>
            e.${f.name} = Business.richText("${f.label}", u.${f.name}, ${f.required?c}, <#if d.attachments>attachments.list("${d.menuId}", e.number).filter { it.mime.startsWith("image/") }.map { it.id }.toSet()<#else>emptySet()</#if>)
<#else>
            Business.check("${f.label}", u.${f.name}, required = ${f.required?c}, maxLength = ${f.maxLength}, type = Business.Type.${f.businessType})
<#if f.hasOptions>
            Business.checkOption("${f.label}", u.${f.name}, setOf(<#list f.options as o>"${o.value}"<#sep>, </#sep></#list>), multiple = ${f.multiple?c})
</#if>
            e.${f.name} = u.${f.name}
</#if>
        }
</#list>
        e.updatedAt = Business.now()
        e.updatedBy = Business.actor(req)
        return detail(repo.save(e))
    }

</#if>
<#if d.has("delete")>
    <@api "delete"/>
    @PostMapping("/api/${d.menuId}/delete")
    open fun delete(
        @RequestBody k: ${d.entity}Key,
<#if d.scoped>
        req: HttpServletRequest,
</#if>
    ): ${d.entity}Deleted {
        val e = <@find "k.number"/> ?: Business.notFound()
<#if d.attachments>
        attachments.deleteAll("${d.menuId}", e.number)
</#if>
        repo.delete(e)
        return ${d.entity}Deleted(e.number)
    }

</#if>
<#if d.has("download")>
    /** 다운로드 — 사유 · 항목별 형태와 건수 · 파일 형식 · 암호화 여부가 감사 로그에 남는다 (docs/07. 개인정보 처리.md §3) */
    <@api "download"/>
    @PostMapping("/api/${d.menuId}/download")
    open fun download(
        @RequestBody q: ${d.entity}Download,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val s = ${d.entity}Search(<#list d.searchFields as f>${f.name} = q.${f.name}<#sep>, </#sep></#list>)
        // 건수 상한 — 전부를 한 번에 메모리로 읽어 CSV 로 만들기 때문에 먼저 센다
        Business.checkDownloadRows(repo.count(<@query/>))
        val rows =
            repo.findAll(<@query/>, Sort.by(Sort.Direction.DESC, "id")).map {
                listOf<Any?>(it.number<#list d.fields as f>, it.${f.name}</#list>)
            }
        val columns =
            listOf(
                Business.Column("번호", null),
<#list d.fields as f>
                Business.Column("${f.label}", <#if f.pii??>PiiType.${f.pii}<#else>null</#if>),
</#list>
            )
        Downloads.declare(req, q.reason, Business.piiCounts(columns, rows).map { (t, n) -> Downloads.Item(t, Downloads.Form.MASKED, n) }, "csv", false)
        return ResponseEntity
            .ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${d.menuId}.csv\"")
            .header("X-Content-Type-Options", "nosniff")
            .contentType(MediaType("text", "csv", Charsets.UTF_8))
            .body(Business.csv(columns, rows))
    }

</#if>
<#if d.attachments>
    /** 첨부 — 업무 행의 권한 · 데이터 범위를 지난 뒤에만 공통 라이브러리를 부른다 (docs/21. 파일 저장.md §2-5) */
    @Autowired
    protected lateinit var attachments: Attachments

    <@fileApi "detail" ""/>
    @PostMapping("/api/${d.menuId}/attachment/list")
    open fun attachmentList(
        @RequestBody k: AttachmentKey,
<#if d.scoped>
        req: HttpServletRequest,
</#if>
    ): List<AttachmentRow> {
        val e = <@find "k.number"/> ?: Business.notFound()
        return attachments.list("${d.menuId}", e.number)
    }

    <@fileApi "update" "FILE_UPLOAD"/>
    @PostMapping("/api/${d.menuId}/attachment/upload")
    open fun attachmentUpload(
        @RequestParam("number") number: String,
        @RequestPart("file") file: MultipartFile,
        req: HttpServletRequest,
    ): AttachmentRow {
        val e = <@find "number"/> ?: Business.notFound()
        return attachments.save("${d.menuId}", e.number, file, req)
    }

    <@fileApi "detail" "FILE_DOWNLOAD"/>
    @PostMapping("/api/${d.menuId}/attachment/download")
    open fun attachmentDownload(
        @RequestBody q: AttachmentDownload,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val e = <@find "q.number"/> ?: Business.notFound()
        return attachments.download("${d.menuId}", q.copy(number = e.number), req)
    }

    /** 첨부 이미지 표시 — 서버가 다시 인코딩한 JPEG · PNG 만 */
    <@fileApi "detail" ""/>
    @PostMapping("/api/${d.menuId}/attachment/image")
    open fun attachmentImage(
        @RequestBody r: AttachmentRef,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val e = <@find "r.number"/> ?: Business.notFound()
        return attachments.image("${d.menuId}", r.copy(number = e.number), req)
    }

    <@fileApi "update" "FILE_DELETE"/>
    @PostMapping("/api/${d.menuId}/attachment/delete")
    open fun attachmentDelete(
        @RequestBody r: AttachmentRef,
        req: HttpServletRequest,
    ): AttachmentRef {
        val e = <@find "r.number"/> ?: Business.notFound()
        attachments.delete("${d.menuId}", r.copy(number = e.number), req)
        return r
    }

</#if>
<#if d.scoped>
    /** 범위 기준값은 세션에서만 — 확장 파일이 덮어쓰지 못하게 닫아 둔다 (docs/14. 빌더 구조.md §6-10) */
    private fun scope(req: HttpServletRequest): String = Business.scopeValue(req, Business.Scope.${d.scopeType})

<#if d.has("list") || d.has("download")>
    private fun scopedSpec(s: ${d.entity}Search, req: HttpServletRequest): Specification<${d.entity}> {
        val value = scope(req)
        return spec(s).and(Specification { root, _, cb -> cb.equal(root.get<String>("${d.scopeField.name}"), value) })
    }

</#if>
</#if>
    protected open fun spec(s: ${d.entity}Search): Specification<${d.entity}> =
        Specification { root, _, cb ->
            val p = mutableListOf<Predicate>()
<#list d.searchFields as f>
<#if f.type == "string">
            s.${f.name}?.takeIf { it.isNotBlank() }?.let { p += cb.like(root.get("${f.name}"), "%" + it.replace("%", "").replace("_", "") + "%") }
<#else>
            s.${f.name}?.let { p += cb.equal(root.get<Any>("${f.name}"), it) }
</#if>
</#list>
            cb.and(*p.toTypedArray())
        }

    protected fun row(<#if d.attachments>
        e: ${d.entity},
        files: Int,
    <#else>e: ${d.entity}</#if>) =
        ${d.entity}Row(
            e.number<#list d.listFields as f>, e.${f.name}</#list>, e.createdBy, e.createdAt<#if d.hasRich>, Business.excerpt(e.${d.richField})</#if><#if d.attachments>, files</#if>,
        )

    protected fun detail(e: ${d.entity}) =
        ${d.entity}Detail(e.number<#list d.fields as f>, e.${f.name}</#list>, e.createdAt, e.createdBy, e.updatedAt, e.updatedBy)
}
