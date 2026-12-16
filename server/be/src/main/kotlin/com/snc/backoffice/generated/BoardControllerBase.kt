// 생성된 파일 — 고치지 말 것, 정의: definitions/board.yaml (docs/14. 빌더 구조.md §3-3)
// 바꿀 곳: custom/ 의 확장 파일, 또는 정의 파일을 고치고 ./gradlew generate
package com.snc.backoffice.generated

import backoffice.server.attachment.AttachmentDownload
import backoffice.server.attachment.AttachmentKey
import backoffice.server.attachment.AttachmentRef
import backoffice.server.attachment.AttachmentRow
import backoffice.server.attachment.Attachments
import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.business.BusinessNumbers
import backoffice.server.web.BackofficeApi
import backoffice.server.web.DashboardColumn
import backoffice.server.web.Page
import jakarta.persistence.criteria.Predicate
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.multipart.MultipartFile

/**
 * 게시판 API — 기능마다 가장 낮은 역할 하나 (docs/14. 빌더 구조.md §6). 정의에 없는 기능은 만들지 않는다 (§6-4).
 * 감사 로그 · 응답 마스킹 · 개인정보 암호화는 공통 라이브러리가 지나가며 건다 (§4) — 여기서 부르지 않는다.
 * 확장은 custom/BoardController.kt 에서 메서드를 덮어쓴다 (§3-2).
 */
abstract class BoardControllerBase(
    protected val repo: BoardRepository,
) {
    @Autowired
    protected lateinit var numbers: BusinessNumbers

    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/board/list")
    open fun list(
        @RequestBody s: BoardSearch,
    ): Page<BoardRow> {
        val page = repo.findAll(spec(s), PageRequest.of(Page.check(s.page, s.size) - 1, s.size, Sort.by(Sort.Direction.DESC, "id")))
        // 첨부 수는 한 번에 센다 — 줄마다 묻지 않는다
        val files = attachments.counts("board", page.content.map { it.number })
        return Page(page.content.map { row(it, files[it.number] ?: 0) }, s.page.coerceAtLeast(1), s.size, page.totalElements.toInt())
    }

    /** 대시보드 카드 — 목록과 같은 권한 · 데이터 범위 · 개인정보 가리기. 조건은 정의 파일에 적은 같은 값 비교뿐이다 (docs/14. 빌더 구조.md §6-14) */
    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/board/dashboard")
    open fun dashboard(): BoardDashboard {
        val base = spec(BoardSearch())
        val cards =
            listOf(
                BoardCard("menu:board:0", "recent", "최근 게시글", null, recent(base, 5)),
            )
        return BoardDashboard(cards, listOf(DashboardColumn("title", "제목")))
    }

    private fun recent(
        base: Specification<Board>,
        size: Int,
    ): List<BoardRow> {
        val rows = repo.findAll(base, PageRequest.of(0, size, Sort.by(Sort.Direction.DESC, "id"))).content
        val files = attachments.counts("board", rows.map { it.number })
        return rows.map { row(it, files[it.number] ?: 0) }
    }

    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/board/detail")
    open fun detail(
        @RequestBody k: BoardKey,
    ): BoardDetail = detail(repo.findByNumber(k.number) ?: Business.notFound())

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/board/create")
    open fun create(
        @RequestBody c: BoardCreate,
        req: HttpServletRequest,
    ): BoardDetail {
        Business.check("제목", c.title, required = true, maxLength = 100, type = Business.Type.STRING)
        val now = Business.now()
        val e =
            Board(
                number = numbers.next("BRD", "board"),
                title = c.title,
                content = Business.richText("내용", c.content, true, emptySet()),
                createdAt = now,
                createdBy = Business.actor(req),
                updatedAt = now,
                updatedBy = Business.actor(req),
            )
        return detail(repo.save(e))
    }

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/board/update")
    open fun update(
        @RequestBody u: BoardUpdate,
        req: HttpServletRequest,
    ): BoardDetail {
        val e = repo.findByNumber(u.number) ?: Business.notFound()
        if (u.title != null) {
            Business.check("제목", u.title, required = true, maxLength = 100, type = Business.Type.STRING)
            e.title = u.title
        }
        if (u.content != null) {
            e.content =
                Business.richText(
                    "내용",
                    u.content,
                    true,
                    attachments
                        .list("board", e.number)
                        .filter { it.mime.startsWith("image/") }
                        .map { it.id }
                        .toSet(),
                )
        }
        e.updatedAt = Business.now()
        e.updatedBy = Business.actor(req)
        return detail(repo.save(e))
    }

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/board/delete")
    open fun delete(
        @RequestBody k: BoardKey,
    ): BoardDeleted {
        val e = repo.findByNumber(k.number) ?: Business.notFound()
        attachments.deleteAll("board", e.number)
        repo.delete(e)
        return BoardDeleted(e.number)
    }

    /** 첨부 — 업무 행의 권한 · 데이터 범위를 지난 뒤에만 공통 라이브러리를 부른다 (docs/21. 파일 저장.md §2-5) */
    @Autowired
    protected lateinit var attachments: Attachments

    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/board/attachment/list")
    open fun attachmentList(
        @RequestBody k: AttachmentKey,
    ): List<AttachmentRow> {
        val e = repo.findByNumber(k.number) ?: Business.notFound()
        return attachments.list("board", e.number)
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = "FILE_UPLOAD")
    @PostMapping("/api/board/attachment/upload")
    open fun attachmentUpload(
        @RequestParam("number") number: String,
        @RequestPart("file") file: MultipartFile,
        req: HttpServletRequest,
    ): AttachmentRow {
        val e = repo.findByNumber(number) ?: Business.notFound()
        return attachments.save("board", e.number, file, req)
    }

    @BackofficeApi(minRole = [MinRole.USER], action = "FILE_DOWNLOAD")
    @PostMapping("/api/board/attachment/download")
    open fun attachmentDownload(
        @RequestBody q: AttachmentDownload,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val e = repo.findByNumber(q.number) ?: Business.notFound()
        return attachments.download("board", q.copy(number = e.number), req)
    }

    /** 첨부 이미지 표시 — 서버가 다시 인코딩한 JPEG · PNG 만 */
    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/board/attachment/image")
    open fun attachmentImage(
        @RequestBody r: AttachmentRef,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val e = repo.findByNumber(r.number) ?: Business.notFound()
        return attachments.image("board", r.copy(number = e.number), req)
    }

    @BackofficeApi(minRole = [MinRole.OWNER], action = "FILE_DELETE")
    @PostMapping("/api/board/attachment/delete")
    open fun attachmentDelete(
        @RequestBody r: AttachmentRef,
        req: HttpServletRequest,
    ): AttachmentRef {
        val e = repo.findByNumber(r.number) ?: Business.notFound()
        attachments.delete("board", r.copy(number = e.number), req)
        return r
    }

    protected open fun spec(s: BoardSearch): Specification<Board> =
        Specification { root, _, cb ->
            val p = mutableListOf<Predicate>()
            s.title?.takeIf { it.isNotBlank() }?.let { p += cb.like(root.get("title"), "%" + it.replace("%", "").replace("_", "") + "%") }
            cb.and(*p.toTypedArray())
        }

    protected fun row(
        e: Board,
        files: Int,
    ) = BoardRow(
        e.number,
        e.title,
        e.createdBy,
        e.createdAt,
        Business.excerpt(e.content),
        files,
    )

    protected fun detail(e: Board) = BoardDetail(e.number, e.title, e.content, e.createdAt, e.createdBy, e.updatedAt, e.updatedBy)
}
