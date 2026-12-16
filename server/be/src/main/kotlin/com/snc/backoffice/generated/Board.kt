// 생성된 파일 — 고치지 말 것, 정의: definitions/board.yaml (docs/14. 빌더 구조.md §3-3)
// 바꿀 곳: custom/ 의 확장 파일, 또는 정의 파일을 고치고 ./gradlew generate
package com.snc.backoffice.generated

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor

/** 게시판 — 개인정보 칸은 저장할 때 공통 라이브러리가 암호화한다 (docs/14. 빌더 구조.md §4-2) */
@Entity
@Table(name = "board")
class Board(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) @Column(columnDefinition = "INTEGER") var id: Long? = null,
    /** 업무 번호 — BRD-U<YYMMDD>-N<6자리> (docs/02. API 규칙.md §1-5) */
    @Column(nullable = false, unique = true) var number: String = "",
    /** 제목 */
    @Column(name = "title") var title: String? = null,
    /** 내용 */
    @Column(name = "content") var content: String? = null,
    @Column(name = "created_at", nullable = false) var createdAt: String = "",
    @Column(name = "created_by", nullable = false) var createdBy: String = "",
    @Column(name = "updated_at", nullable = false) var updatedAt: String = "",
    @Column(name = "updated_by", nullable = false) var updatedBy: String = "",
)

interface BoardRepository :
    JpaRepository<Board, Long>,
    JpaSpecificationExecutor<Board> {
    fun findByNumber(number: String): Board?
}
