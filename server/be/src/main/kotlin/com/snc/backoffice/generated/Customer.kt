// 생성된 파일 — 고치지 말 것, 정의: definitions/customer.yaml (docs/14. 빌더 구조.md §3-3)
// 바꿀 곳: custom/ 의 확장 파일, 또는 정의 파일을 고치고 ./gradlew generate
package com.snc.backoffice.generated

import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.pii.PiiConverters
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor

/** 고객 관리 — 개인정보 칸은 저장할 때 공통 라이브러리가 암호화한다 (docs/14. 빌더 구조.md §4-2) */
@Entity
@Table(name = "customer")
class Customer(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) @Column(columnDefinition = "INTEGER") var id: Long? = null,
    /** 업무 번호 — CUS-U<YYMMDD>-N<6자리> (docs/02. API 규칙.md §1-5) */
    @Column(nullable = false, unique = true) var number: String = "",
    /** 이름 */
    @Pii(PiiType.NAME_KO) @Convert(converter = PiiConverters.NameKo::class) @Column(name = "name", columnDefinition = "BLOB") var name: String? = null,
    /** 주민등록번호 */
    @Pii(PiiType.RRN) @Convert(converter = PiiConverters.Rrn::class) @Column(name = "rrn", columnDefinition = "BLOB") var rrn: String? = null,
    /** 휴대폰 */
    @Pii(PiiType.PHONE) @Convert(converter = PiiConverters.Phone::class) @Column(name = "phone", columnDefinition = "BLOB") var phone: String? = null,
    /** 등급 */
    @Column(name = "grade") var grade: String? = null,
    /** 가입일 */
    @Column(name = "joined_on") var joinedOn: String? = null,
    /** VIP */
    @Column(name = "vip", columnDefinition = "INTEGER") var vip: Boolean? = null,
    /** 한도 */
    @Column(name = "limit_amount") var limitAmount: String? = null,
    @Column(name = "created_at", nullable = false) var createdAt: String = "",
    @Column(name = "created_by", nullable = false) var createdBy: String = "",
    @Column(name = "updated_at", nullable = false) var updatedAt: String = "",
    @Column(name = "updated_by", nullable = false) var updatedBy: String = "",
)

interface CustomerRepository :
    JpaRepository<Customer, Long>,
    JpaSpecificationExecutor<Customer> {
    fun findByNumber(number: String): Customer?
}
