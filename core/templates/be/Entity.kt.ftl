<#include "header.ftl">
package ${pkg}.generated

<#if d.hasPii>
import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.pii.PiiConverters
</#if>
import jakarta.persistence.Column
<#if d.hasPii>
import jakarta.persistence.Convert
</#if>
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor

/** ${d.menuName} — 개인정보 칸은 저장할 때 공통 라이브러리가 암호화한다 (docs/14. 빌더 구조.md §4-2) */
@Entity
@Table(name = "${d.table}")
class ${d.entity}(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) @Column(columnDefinition = "INTEGER") var id: Long? = null,
    /** 업무 번호 — ${d.numberPrefix}-U<YYMMDD>-N<6자리> (docs/02. API 규칙.md §1-5) */
    @Column(nullable = false, unique = true) var number: String = "",
<#list d.fields as f>
    /** ${f.label} */
<#if f.pii??>
    @Pii(PiiType.${f.pii}) @Convert(converter = PiiConverters.${f.converter}::class) @Column(name = "${f.column}", columnDefinition = "BLOB") var ${f.name}: String? = null,
<#elseif f.type == "boolean">
    @Column(name = "${f.column}", columnDefinition = "INTEGER") var ${f.name}: Boolean? = null,
<#else>
    @Column(name = "${f.column}") var ${f.name}: String? = null,
</#if>
</#list>
    @Column(name = "created_at", nullable = false) var createdAt: String = "",
    @Column(name = "created_by", nullable = false) var createdBy: String = "",
    @Column(name = "updated_at", nullable = false) var updatedAt: String = "",
    @Column(name = "updated_by", nullable = false) var updatedBy: String = "",
)

interface ${d.entity}Repository :
    JpaRepository<${d.entity}, Long>,
    JpaSpecificationExecutor<${d.entity}> {
    fun findByNumber(number: String): ${d.entity}?
<#if d.scoped>

    fun findByNumberAnd${d.scopeField.upper}(number: String, ${d.scopeField.name}: String): ${d.entity}?
</#if>
}
