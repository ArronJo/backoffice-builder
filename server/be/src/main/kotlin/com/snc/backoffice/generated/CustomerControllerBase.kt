// 생성된 파일 — 고치지 말 것, 정의: definitions/customer.yaml (docs/14. 빌더 구조.md §3-3)
// 바꿀 곳: custom/ 의 확장 파일, 또는 정의 파일을 고치고 ./gradlew generate
package com.snc.backoffice.generated

import backoffice.pii.PiiType
import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.business.BusinessNumbers
import backoffice.server.pii.Downloads
import backoffice.server.pii.PiiScreen
import backoffice.server.web.BackofficeApi
import backoffice.server.web.DashboardColumn
import backoffice.server.web.Page
import jakarta.persistence.criteria.Predicate
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody

/**
 * 고객 관리 API — 기능마다 가장 낮은 역할 하나 (docs/14. 빌더 구조.md §6). 정의에 없는 기능은 만들지 않는다 (§6-4).
 * 감사 로그 · 응답 마스킹 · 개인정보 암호화는 공통 라이브러리가 지나가며 건다 (§4) — 여기서 부르지 않는다.
 * 확장은 custom/CustomerController.kt 에서 메서드를 덮어쓴다 (§3-2).
 */
abstract class CustomerControllerBase(
    protected val repo: CustomerRepository,
) {
    @Autowired
    protected lateinit var numbers: BusinessNumbers

    @BackofficeApi(minRole = [MinRole.USER])
    @PiiScreen("customer")
    @PostMapping("/api/customer/list")
    open fun list(
        @RequestBody s: CustomerSearch,
    ): Page<CustomerRow> {
        val page = repo.findAll(spec(s), PageRequest.of(Page.check(s.page, s.size) - 1, s.size, Sort.by(Sort.Direction.DESC, "id")))
        return Page(page.content.map { row(it) }, s.page.coerceAtLeast(1), s.size, page.totalElements.toInt())
    }

    /** 대시보드 카드 — 목록과 같은 권한 · 데이터 범위 · 개인정보 가리기. 조건은 정의 파일에 적은 같은 값 비교뿐이다 (docs/14. 빌더 구조.md §6-14) */
    @BackofficeApi(minRole = [MinRole.USER])
    @PiiScreen("customer")
    @PostMapping("/api/customer/dashboard")
    open fun dashboard(): CustomerDashboard {
        val base = spec(CustomerSearch())
        val cards =
            listOf(
                CustomerCard("menu:customer:0", "count", "전체 고객", repo.count(base), null),
                CustomerCard("menu:customer:1", "count", "VIP 고객", repo.count(base.and(same("vip", true))), null),
                CustomerCard("menu:customer:2", "recent", "최근 등록 고객", null, recent(base, 5)),
            )
        return CustomerDashboard(cards, listOf(DashboardColumn("name", "이름"), DashboardColumn("rrn", "주민등록번호"), DashboardColumn("grade", "등급"), DashboardColumn("joinedOn", "가입일")))
    }

    private fun same(
        field: String,
        value: Any,
    ): Specification<Customer> = Specification { root, _, cb -> cb.equal(root.get<Any>(field), value) }

    private fun recent(
        base: Specification<Customer>,
        size: Int,
    ): List<CustomerRow> {
        val rows = repo.findAll(base, PageRequest.of(0, size, Sort.by(Sort.Direction.DESC, "id"))).content
        return rows.map { row(it) }
    }

    @BackofficeApi(minRole = [MinRole.USER])
    @PiiScreen("customer")
    @PostMapping("/api/customer/detail")
    open fun detail(
        @RequestBody k: CustomerKey,
    ): CustomerDetail = detail(repo.findByNumber(k.number) ?: Business.notFound())

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/customer/create")
    open fun create(
        @RequestBody c: CustomerCreate,
        req: HttpServletRequest,
    ): CustomerDetail {
        Business.check("이름", c.name, required = true, maxLength = 50, type = Business.Type.STRING)
        Business.check("주민등록번호", c.rrn, required = false, maxLength = 200, type = Business.Type.STRING)
        Business.check("휴대폰", c.phone, required = false, maxLength = 200, type = Business.Type.STRING)
        Business.check("등급", c.grade, required = false, maxLength = 10, type = Business.Type.STRING)
        Business.check("가입일", c.joinedOn, required = false, maxLength = 0, type = Business.Type.DATE)
        Business.check("VIP", c.vip, required = false, maxLength = 0, type = Business.Type.BOOLEAN)
        Business.check("한도", c.limitAmount, required = false, maxLength = 0, type = Business.Type.DECIMAL)
        val now = Business.now()
        val e =
            Customer(
                number = numbers.next("CUS", "customer"),
                name = c.name,
                rrn = c.rrn,
                phone = c.phone,
                grade = c.grade,
                joinedOn = c.joinedOn,
                vip = c.vip,
                limitAmount = c.limitAmount,
                createdAt = now,
                createdBy = Business.actor(req),
                updatedAt = now,
                updatedBy = Business.actor(req),
            )
        return detail(repo.save(e))
    }

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/customer/update")
    open fun update(
        @RequestBody u: CustomerUpdate,
        req: HttpServletRequest,
    ): CustomerDetail {
        val e = repo.findByNumber(u.number) ?: Business.notFound()
        if (u.name != null) {
            Business.check("이름", u.name, required = true, maxLength = 50, type = Business.Type.STRING)
            e.name = u.name
        }
        if (u.rrn != null) {
            Business.check("주민등록번호", u.rrn, required = false, maxLength = 200, type = Business.Type.STRING)
            e.rrn = u.rrn
        }
        if (u.phone != null) {
            Business.check("휴대폰", u.phone, required = false, maxLength = 200, type = Business.Type.STRING)
            e.phone = u.phone
        }
        if (u.grade != null) {
            Business.check("등급", u.grade, required = false, maxLength = 10, type = Business.Type.STRING)
            e.grade = u.grade
        }
        if (u.joinedOn != null) {
            Business.check("가입일", u.joinedOn, required = false, maxLength = 0, type = Business.Type.DATE)
            e.joinedOn = u.joinedOn
        }
        if (u.vip != null) {
            Business.check("VIP", u.vip, required = false, maxLength = 0, type = Business.Type.BOOLEAN)
            e.vip = u.vip
        }
        if (u.limitAmount != null) {
            Business.check("한도", u.limitAmount, required = false, maxLength = 0, type = Business.Type.DECIMAL)
            e.limitAmount = u.limitAmount
        }
        e.updatedAt = Business.now()
        e.updatedBy = Business.actor(req)
        return detail(repo.save(e))
    }

    @BackofficeApi(minRole = [MinRole.OWNER], approval = "customer.delete")
    @PostMapping("/api/customer/delete")
    open fun delete(
        @RequestBody k: CustomerKey,
    ): CustomerDeleted {
        val e = repo.findByNumber(k.number) ?: Business.notFound()
        repo.delete(e)
        return CustomerDeleted(e.number)
    }

    /** 다운로드 — 사유 · 항목별 형태와 건수 · 파일 형식 · 암호화 여부가 감사 로그에 남는다 (docs/07. 개인정보 처리.md §3) */
    @BackofficeApi(minRole = [MinRole.OWNER], action = "FILE_DOWNLOAD")
    @PostMapping("/api/customer/download")
    open fun download(
        @RequestBody q: CustomerDownload,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val s = CustomerSearch(grade = q.grade)
        // 건수 상한 — 전부를 한 번에 메모리로 읽어 CSV 로 만들기 때문에 먼저 센다
        Business.checkDownloadRows(repo.count(spec(s)))
        val rows =
            repo.findAll(spec(s), Sort.by(Sort.Direction.DESC, "id")).map {
                listOf<Any?>(it.number, it.name, it.rrn, it.phone, it.grade, it.joinedOn, it.vip, it.limitAmount)
            }
        val columns =
            listOf(
                Business.Column("번호", null),
                Business.Column("이름", PiiType.NAME_KO),
                Business.Column("주민등록번호", PiiType.RRN),
                Business.Column("휴대폰", PiiType.PHONE),
                Business.Column("등급", null),
                Business.Column("가입일", null),
                Business.Column("VIP", null),
                Business.Column("한도", null),
            )
        Downloads.declare(req, q.reason, Business.piiCounts(columns, rows).map { (t, n) -> Downloads.Item(t, Downloads.Form.MASKED, n) }, "csv", false)
        return ResponseEntity
            .ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"customer.csv\"")
            .header("X-Content-Type-Options", "nosniff")
            .contentType(MediaType("text", "csv", Charsets.UTF_8))
            .body(Business.csv(columns, rows))
    }

    protected open fun spec(s: CustomerSearch): Specification<Customer> =
        Specification { root, _, cb ->
            val p = mutableListOf<Predicate>()
            s.grade?.takeIf { it.isNotBlank() }?.let { p += cb.like(root.get("grade"), "%" + it.replace("%", "").replace("_", "") + "%") }
            cb.and(*p.toTypedArray())
        }

    protected fun row(e: Customer) =
        CustomerRow(
            e.number,
            e.name,
            e.rrn,
            e.grade,
            e.joinedOn,
            e.createdBy,
            e.createdAt,
        )

    protected fun detail(e: Customer) =
        CustomerDetail(e.number, e.name, e.rrn, e.phone, e.grade, e.joinedOn, e.vip, e.limitAmount, e.createdAt, e.createdBy, e.updatedAt, e.updatedBy)
}
