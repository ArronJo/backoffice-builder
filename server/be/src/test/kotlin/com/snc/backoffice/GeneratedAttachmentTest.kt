package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.audit.ChainWorker
import backoffice.server.auth.MinRole
import backoffice.server.auth.Role
import backoffice.server.business.Business
import backoffice.server.web.Menu
import backoffice.server.web.MenuCatalog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

/** 이 서버의 정의에는 없는 모양의 메뉴 — 부서 · 본인 범위, primary-owner 전용 (docs/21. 파일 저장.md §11-1-1 시험) */
@TestConfiguration(proxyBeanMethods = false)
class LimitedMenus {
    @Bean
    fun menuCatalog() =
        MenuCatalog {
            val open = features(MinRole.USER, MinRole.OWNER)
            listOf(
                Menu("hr-case", "인사 사례", 100, open, scope = Menu.Scope(Business.Scope.DEPT, "hr_case", "dept_code")),
                Menu("my-case", "내 사례", 101, open, scope = Menu.Scope(Business.Scope.OWNER, "hr_case", "emp_no")),
                Menu("top-read", "최고 관리자 열람", 102, features(MinRole.PRIMARY_OWNER, MinRole.PRIMARY_OWNER)),
                Menu("top-write", "최고 관리자 수정", 103, features(MinRole.OWNER, MinRole.PRIMARY_OWNER)),
            )
        }

    private fun features(
        detail: MinRole,
        update: MinRole,
    ) = mapOf("detail" to Menu.Feature(detail, false), "update" to Menu.Feature(update, false))
}

/** 첨부 파일 — 폴더 구조 · 암호문 저장 · 내용 검사 · 권한 · 글 삭제 시 파일 삭제 (docs/21. 파일 저장.md) */
@SpringBootTest(classes = [Application::class, LimitedMenus::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GeneratedAttachmentTest {
    companion object {
        private lateinit var keyDir: Path

        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            keyDir = TestKeys.register(r, Files.createTempDirectory("attach-db").resolve("t.db"))
        }

        const val PW = "Test!2026aa"
        const val MARK = "PLAINTEXT-MARKER-7f3a"
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var jdbc: JdbcClient

    @Autowired lateinit var worker: ChainWorker

    private val uploads get() = keyDir.resolve("uploads")

    /** [LimitedMenus] 의 업무 표 — 생성한 메뉴라면 마이그레이션이 만든다 */
    @BeforeEach
    fun hrCase() {
        jdbc.sql("CREATE TABLE IF NOT EXISTS hr_case (id INTEGER PRIMARY KEY, number TEXT NOT NULL UNIQUE, dept_code TEXT, emp_no TEXT)").update()
    }

    private fun who(
        id: String,
        role: Role,
        dept: String = "D1",
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", dept, "t", null)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun pdf() =
        (
            "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 9999 0 R /Title ($MARK) >>\nendobj\n" +
                "9999 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"
        ).toByteArray()

    private fun png(): ByteArray {
        val out = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out)
        return out.toByteArray()
    }

    private fun docx(vararg extra: Pair<String, String>): ByteArray {
        val main = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
        val types = """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Override PartName="/word/document.xml" ContentType="$main"/></Types>"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((n, v) in listOf("[Content_Types].xml" to types, "word/document.xml" to "<w:document xmlns:w=\"urn:w\"/>") + extra) {
                z.putNextEntry(ZipEntry(n))
                z.write(v.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun notice(owner: Browser): String {
        val r = owner.post("/api/board/create", mapOf("title" to "공지", "content" to """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"내용"}]}]}"""))
        assertEquals(200, r.status, r.toString())
        return r.body["number"].asString()
    }

    @Test
    fun `저장 — 메뉴 번호 폴더에 암호문으로, 내려받으면 원본, 글을 지우면 파일도 지운다`() {
        val owner = who("owner101", Role.OWNER)
        val user = who("user1001", Role.USER)
        val number = notice(owner)

        assertEquals(403, user.upload("/api/board/attachment/upload", number, "a.pdf", pdf()).status)
        val saved = owner.upload("/api/board/attachment/upload", number, "홍길동_신분증.pdf", pdf())
        assertEquals(200, saved.status, saved.toString())
        val id = saved.body["id"].asString()
        assertEquals("UNSCANNED", saved.body["scan"].asString())

        val file = uploads.resolve("board/$number/$id.bin")
        assertTrue(Files.isRegularFile(file), file.toString())
        // POSIX 권한이 없는 파일 시스템(Windows)에서는 보지 않는다 — 그곳은 폴더의 접근 권한에 맡긴다
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        }
        assertFalse(MARK in String(Files.readAllBytes(file), Charsets.ISO_8859_1))
        val rawName =
            jdbc
                .sql("SELECT name FROM bo_attachment WHERE id = ?")
                .param(id)
                .query(ByteArray::class.java)
                .single()
        assertFalse("신분증".toByteArray().toString(Charsets.ISO_8859_1) in String(rawName, Charsets.ISO_8859_1))

        assertEquals("홍길동_신분증.pdf", user.post("/api/board/attachment/list", mapOf("number" to number)).body[0]["name"].asString())
        assertEquals("다운로드 사유를 입력하세요.", user.post("/api/board/attachment/download", mapOf("number" to number, "id" to id)).message())
        val got = user.postRaw("/api/board/attachment/download", mapOf("number" to number, "id" to id, "reason" to "확인"))
        assertEquals(200, got.first)
        assertTrue(MARK in got.second)

        // 다른 메뉴 · 다른 번호로는 같은 파일 ID 를 받지 못한다
        assertEquals(404, user.post("/api/bo-notice/attachment/download", mapOf("number" to number, "id" to id, "reason" to "확인")).status)
        val other = notice(owner)
        assertEquals(404, user.post("/api/board/attachment/download", mapOf("number" to other, "id" to id, "reason" to "확인")).status)

        assertEquals(200, owner.post("/api/board/delete", mapOf("number" to number)).status)
        assertFalse(Files.exists(file))
        assertFalse(Files.exists(file.parent))
        assertEquals(
            0L,
            jdbc
                .sql("SELECT COUNT(*) FROM bo_attachment WHERE number = ?")
                .param(number)
                .query(Long::class.java)
                .single(),
        )
    }

    @Test
    fun `업로드 파일 관리 — owner 이상만, 이름은 가리고 개인정보 보기로만 원문, 내려받기는 사유, 삭제는 사유 · 비밀번호`() {
        val owner = who("owner102", Role.OWNER)
        val user = who("user1002", Role.USER)
        val number = notice(owner)
        val id = owner.upload("/api/board/attachment/upload", number, "홍길동_신분증.pdf", pdf()).body["id"].asString()
        val query = """{"menu":"board","page":"1","size":"25"}"""

        val denied = user.postJson("/api/attachments/list", query)
        assertEquals(403, denied.status, denied.toString())
        val list = owner.postJson("/api/attachments/list", query)
        assertEquals(200, list.status, list.toString())
        val row = list.body["items"].first { it["id"].asString() == id }
        assertEquals("홍*****증.pdf", row["name"].asString())
        assertEquals(number, row["number"].asString())

        // 개인정보 보기 — 비밀번호를 다시 확인한 1회 권한으로만 원문
        val token =
            owner
                .post(
                    "/api/pii/auth",
                    mapOf("api" to "/api/attachments/list", "query" to query, "sealed" to owner.seal("/api/pii/auth", mapOf("password" to PW))),
                ).body["token"]
                .asString()
        val revealed = owner.postJson("/api/attachments/list", query, mapOf("Pii-Reveal" to token))
        assertTrue(revealed.body["items"].any { it["name"].asString() == "홍길동_신분증.pdf" }, revealed.toString())
        assertEquals("PII_REVEAL_EXPIRED", owner.postJson("/api/attachments/list", query, mapOf("Pii-Reveal" to token)).code())

        assertEquals("다운로드 사유를 입력하세요.", owner.post("/api/attachments/download", mapOf("id" to id)).message())
        val got = owner.postRaw("/api/attachments/download", mapOf("id" to id, "reason" to "점검"))
        assertEquals(200, got.first)
        assertTrue(MARK in got.second)
        // 화면이 조각으로 받으며 진행률을 그리려면 크기를 알아야 한다
        val sized = owner.post("/api/attachments/download", mapOf("id" to id, "reason" to "크기 확인"))
        // PDF 는 서버가 다시 저장한 것을 보관한다 — 크기는 올린 파일이 아니라 보관한 평문 크기 (docs/21. 파일 저장.md §4-2-3)
        val stored =
            jdbc
                .sql("SELECT size FROM bo_attachment WHERE id = ?")
                .param(id)
                .query(Long::class.java)
                .single()
        assertEquals(listOf(stored.toString()), sized.headers["content-length"], sized.headers.toString())
        assertEquals(403, user.post("/api/attachments/download", mapOf("id" to id, "reason" to "점검")).status)

        val file = uploads.resolve("board/$number/$id.bin")
        assertEquals(
            400,
            owner.post("/api/attachments/delete", mapOf("id" to id, "reason" to "", "sealed" to owner.seal("/api/attachments/delete", mapOf("password" to PW)))).status,
        )
        assertEquals(
            "PASSWORD_MISMATCH",
            owner
                .post(
                    "/api/attachments/delete",
                    mapOf("id" to id, "reason" to "중복", "sealed" to owner.seal("/api/attachments/delete", mapOf("password" to "Wrong!2026aa"))),
                ).code(),
        )
        assertTrue(Files.exists(file))
        assertEquals(
            200,
            owner.post("/api/attachments/delete", mapOf("id" to id, "reason" to "중복", "sealed" to owner.seal("/api/attachments/delete", mapOf("password" to PW)))).status,
        )
        assertFalse(Files.exists(file))
        assertEquals(0, owner.post("/api/board/attachment/list", mapOf("number" to number)).body.size())
    }

    /** 게시판에 올린 파일을 [menu] 의 [number] 행에 붙은 것으로 옮긴다 — 생성하지 않은 메뉴의 첨부를 만든다. @return 파일 ID */
    private fun attached(
        owner: Browser,
        menu: String,
        number: String,
    ): String {
        val up = owner.upload("/api/board/attachment/upload", notice(owner), "$menu-$number.pdf", pdf())
        assertEquals(200, up.status, up.toString())
        val id = up.body["id"].asString()
        assertEquals(1, jdbc.sql("UPDATE bo_attachment SET menu = ?, number = ? WHERE id = ?").params(menu, number, id).update())
        return id
    }

    private fun adminList(
        b: Browser,
        menu: String = "",
    ) = b.post("/api/attachments/list", mapOf("menu" to menu, "page" to "1", "size" to "50")).also { assertEquals(200, it.status, it.toString()) }

    private fun ids(
        b: Browser,
        menu: String = "",
    ) = adminList(b, menu)
        .body["items"]
        .values()
        .map { it["id"].asString() }
        .toSet()

    private fun adminDownload(
        b: Browser,
        id: String,
    ) = b.postRaw("/api/attachments/download", mapOf("id" to id, "reason" to "점검")).first

    private fun adminDelete(
        b: Browser,
        id: String,
    ) = b.post("/api/attachments/delete", mapOf("id" to id, "reason" to "점검", "sealed" to b.seal("/api/attachments/delete", mapOf("password" to PW)))).status

    @Test
    fun `업로드 파일 관리 — 메뉴의 데이터 범위 안의 행과 권한이 닿는 메뉴의 파일만 보이고 받고 지운다`() {
        val owner = who("owner103", Role.OWNER)
        val other = who("owner104", Role.OWNER, "D2")
        val primary = who("primary103", Role.PRIMARY_OWNER, "D2")
        val noDept = who("owner105", Role.OWNER, "")
        for ((n, dept, emp) in listOf(Triple("HRC-1", "D1", "E-owner103"), Triple("HRC-2", "D2", "E-owner104"))) {
            jdbc.sql("INSERT INTO hr_case (number, dept_code, emp_no) VALUES (?, ?, ?)").params(n, dept, emp).update()
        }
        // 범위 칸이 빈 행 — 아무의 범위도 아니다
        jdbc.sql("INSERT INTO hr_case (number) VALUES ('HRC-3')").update()
        val d1 = attached(owner, "hr-case", "HRC-1")
        val d2 = attached(owner, "hr-case", "HRC-2")
        val nobody = attached(owner, "hr-case", "HRC-3")
        val mine = attached(owner, "my-case", "HRC-1")
        val theirs = attached(owner, "my-case", "HRC-2")
        val topRead = attached(owner, "top-read", "TOP-1")
        val topWrite = attached(owner, "top-write", "TOP-2")
        // 범위가 없는 메뉴 · 메뉴 목록에 없는 BO 공지는 전과 같다
        val free = attached(owner, "bo-notice", "BON-1")
        val all = setOf(d1, d2, nobody, mine, theirs, topRead, topWrite, free)

        // 목록 — 메뉴를 고르든 고르지 않든 같은 기준이고 건수도 맞는다. primary-owner 도 범위를 따른다
        assertEquals(setOf(d1, mine, topWrite, free), ids(owner) intersect all)
        assertEquals(setOf(d2, theirs, topWrite, free), ids(other) intersect all)
        assertEquals(setOf(d2, topRead, topWrite, free), ids(primary) intersect all)
        assertEquals("1", adminList(owner, "hr-case").body["total"].asString())
        assertEquals(setOf(d1), ids(owner, "hr-case"))
        assertEquals(emptySet<String>(), ids(owner, "top-read"))
        // 부서가 없는 계정 — 그 메뉴만 빠지고 화면은 열린다
        assertEquals(setOf(topWrite, free), ids(noDept) intersect all)
        assertEquals(404, adminDownload(noDept, nobody))
        // 고르기 칸의 메뉴 이름은 그대로다
        assertTrue(
            adminList(owner)
                .body["menus"]
                .values()
                .map { it["id"].asString() }
                .containsAll(listOf("service-block", "hr-case", "top-read", "board")),
        )

        // 정의에서 사라진 메뉴의 파일은 primary-owner 만 다룬다
        val gone = attached(owner, "gone-menu", "GONE-1")
        assertFalse(gone in ids(owner))
        assertEquals(404, adminDownload(owner, gone))
        assertTrue(gone in ids(primary))
        assertEquals(200, adminDelete(primary, gone))

        // 내려받기 — 범위 안은 되고, 밖은 없는 파일과 같은 답
        for (id in listOf(d1, mine, topWrite, free)) assertEquals(200, adminDownload(owner, id))
        for (id in listOf(d2, nobody, theirs, topRead, "없는-파일")) assertEquals(404, adminDownload(owner, id))
        for (id in listOf(d2, topRead)) assertEquals(200, adminDownload(primary, id))
        assertEquals(404, adminDownload(primary, d1))

        // 삭제 — update 권한과 범위를 본다
        for (id in listOf(d2, theirs, topRead, topWrite)) assertEquals(404, adminDelete(owner, id))
        assertEquals(all.size, jdbc.sql("SELECT COUNT(*) FROM bo_attachment WHERE menu <> 'board'").query(Int::class.java).single())
        for (id in listOf(d1, mine, free)) assertEquals(200, adminDelete(owner, id))
        for (id in listOf(d2, topWrite)) assertEquals(200, adminDelete(primary, id))
    }

    @Test
    fun `감사 기록 — 올리기 · 내려받기 · 삭제에 파일 번호와 이름을 가리지 않고 남긴다`() {
        val owner = who("owner102", Role.OWNER)
        val number = notice(owner)
        // 받는 이름이지만 기록기의 패턴 검사(휴대폰 모양)에는 걸린다 — 그래도 가리지 않아야 한다
        val name = "홍길동_10-20260101.pdf"

        fun upload() = owner.upload("/api/board/attachment/upload", number, name, pdf()).body["id"].asString()
        val a = upload()
        val b = upload()
        assertEquals(200, owner.postRaw("/api/board/attachment/download", mapOf("number" to number, "id" to a, "reason" to "확인")).first)
        assertEquals(200, owner.post("/api/board/attachment/delete", mapOf("number" to number, "id" to a)).status)
        val sealed = owner.seal("/api/attachments/delete", mapOf("password" to PW))
        assertEquals(200, owner.post("/api/attachments/delete", mapOf("id" to b, "reason" to "중복", "sealed" to sealed)).status)

        val records =
            jdbc
                .sql("SELECT record FROM bo_audit_outbox UNION ALL SELECT record FROM bo_audit_chain")
                .query(String::class.java)
                .list()
                .filterNotNull()
        for ((action, id) in listOf("FILE_UPLOAD" to a, "FILE_DOWNLOAD" to a, "FILE_DELETE" to a, "FILE_UPLOAD" to b, "FILE_DELETE" to b)) {
            val r = records.single { "\"action\":\"$action\"" in it && id in it }
            assertTrue("\"name\":\"$name\"" in r, r)
        }
        assertTrue(records.any { "FILE_DELETE" in it && b in it && "\"reason\":\"중복\"" in it })

        // 목록의 대상 칸에도 파일 이름이 나온다 (docs/16. 화면.md §1-17)
        worker.tick()
        val today = LocalDate.now(ZoneId.of("Asia/Seoul")).toString()
        val rows = owner.post("/api/audit/list", mapOf("from" to today, "to" to today, "actor" to "owner102", "page" to "1", "size" to "50")).body["page"]["items"]
        val targets = rows.filter { a in it["record"].asString() || b in it["record"].asString() }.map { it["target"].asString() }
        assertEquals(List(5) { name }, targets)
    }

    @Test
    fun `파일 이름에 개인정보가 있으면 거절하고, 그 이름을 감사 기록에도 남기지 않는다`() {
        val owner = who("owner102", Role.OWNER)
        val number = notice(owner)
        for (name in listOf("신청서_740421-1234567.pdf", "x_010_1234_5678.pdf", "card 1234-5678-9012-3456.pdf", "hong@test.com.pdf")) {
            val r = owner.upload("/api/board/attachment/upload", number, name, pdf())
            assertEquals(400, r.status, name)
            assertTrue("개인정보" in r.message().orEmpty(), r.toString())
        }
        assertEquals(0, owner.post("/api/board/attachment/list", mapOf("number" to number)).body.size())
        val records = jdbc.sql("SELECT record FROM bo_audit_outbox UNION ALL SELECT record FROM bo_audit_chain").query(String::class.java).list()
        for (part in listOf("신청서_", "x_010", "1234-5678-9012", "hong@")) assertTrue(records.none { part in it!! }, part)
        // 사람 이름만 있는 파일은 받는다
        assertEquals(200, owner.upload("/api/board/attachment/upload", number, "홍길동_신분증.pdf", pdf()).status)
    }

    @Test
    fun `내용 검사 — 위장 · 매크로 · 큰 파일은 거절하고 디스크에 남기지 않는다`() {
        val owner = who("owner102", Role.OWNER)
        val number = notice(owner)
        val api = "/api/board/attachment/upload"
        val before = jdbc.sql("SELECT COUNT(*) FROM bo_attachment").query(Long::class.java).single()

        assertEquals(400, owner.upload(api, number, "a.exe", pdf()).status)
        assertEquals(400, owner.upload(api, number, "fake.png", pdf()).status)
        assertEquals(400, owner.upload(api, number, "macro.docx", docx("word/vbaProject.bin" to "x")).status)
        assertEquals(413, owner.upload(api, number, "big.pdf", pdf() + ByteArray(31 * 1024 * 1024)).status)
        assertEquals(404, owner.upload(api, "BRD-U000101-N999999", "a.pdf", pdf()).status)
        assertEquals(before, jdbc.sql("SELECT COUNT(*) FROM bo_attachment").query(Long::class.java).single())
        assertFalse(Files.exists(uploads.resolve("board/$number")))

        assertEquals(200, owner.upload(api, number, "ok.docx", docx()).status)
        // 이미지 뒤에 숨긴 데이터는 다시 인코딩하면서 사라진다
        val image = owner.upload(api, number, "a.png", png() + MARK.toByteArray())
        assertEquals(200, image.status, image.toString())
        val got = owner.postRaw("/api/board/attachment/download", mapOf("number" to number, "id" to image.body["id"].asString(), "reason" to "확인"))
        assertFalse(MARK in got.second)

        val del = owner.post("/api/board/attachment/delete", mapOf("number" to number, "id" to image.body["id"].asString()))
        assertEquals(200, del.status)
        assertFalse(Files.exists(uploads.resolve("board/$number/${image.body["id"].asString()}.bin")))
    }
}
