package backoffice.server.attachment

import backoffice.crypto.AesGcmCipher
import backoffice.crypto.Digests
import backoffice.crypto.Randoms
import backoffice.pii.Pii
import backoffice.pii.PiiPatterns
import backoffice.pii.PiiType
import backoffice.server.config.BackofficeProperties
import backoffice.server.db.DbTime
import backoffice.server.pii.Downloads
import backoffice.server.web.ApiException
import backoffice.server.web.Menu
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.multipart.MultipartException
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.multipart.support.StandardMultipartHttpServletRequest
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Semaphore

/** 값의 원본은 docs/21. 파일 저장.md §5 */
object AttachmentLimits {
    const val MAX_FILE_BYTES = 30L * 1024 * 1024
    const val MAX_PIXELS = 40_000_000L
    const val MAX_OFFICE_BYTES = 300L * 1024 * 1024
    const val MAX_OFFICE_ENTRIES = 10_000
    const val MAX_OFFICE_RATIO = 100L
    const val MAX_CONCURRENT = 4

    /** 글 하나에 붙는 파일 수 · 평문 합계 (모의해킹 6차 판단, 사용자 결정 2026-12-10) */
    const val MAX_FILES_PER_ITEM = 20
    const val MAX_ITEM_BYTES = 200L * 1024 * 1024

    /** JPEG 하나의 스캔 수 — 정상 점진적 JPEG 은 10개 안팎이다 (보안 스캔, 2026-12-11) */
    const val MAX_JPEG_SCANS = 100

    fun busy() = ApiException(503, "UPLOAD_BUSY", "파일 처리가 많습니다. 잠시 뒤 다시 시도하세요.", "INVALID")
}

/** 악성코드 검사기 — 사내 백신을 이 경계 뒤에 연결한다. 연결이 없으면 `UNSCANNED` 로 저장한다 (docs/21. 파일 저장.md §9) */
fun interface FileScanner {
    /** 깨끗하면 true, 악성이면 false. 검사기 오류는 예외로 던진다 — 업로드를 거절한다 (§9-7) */
    fun isClean(bytes: ByteArray): Boolean
}

/** 업로드 공용 키 — 파일 키(파일마다 난수)와 파일 이름을 감싼다. 개인정보 키와 나눈다 (docs/21. 파일 저장.md §3-2) */
class UploadCipher(
    val cipher: AesGcmCipher,
)

data class AttachmentKey(
    val number: String = "",
)

data class AttachmentRef(
    val number: String = "",
    val id: String = "",
)

data class AttachmentDownload(
    val number: String = "",
    val id: String = "",
    val reason: String? = null,
)

/** 업로드 파일 관리 화면의 한 줄 — 이름은 풀어 넣고, 응답이 `@Pii` 로 가린다. 원문은 개인정보 보기로만 (docs/21. 파일 저장.md §11) */
data class AttachmentAdminRow(
    val id: String,
    val menu: String,
    val number: String,
    @Pii(PiiType.FILE_NAME) val name: String,
    val mime: String,
    val size: String,
    val scan: String,
    val createdAt: String,
    val createdBy: String,
)

/** 업로드 파일 관리에서 메뉴 하나에 거는 제한 — [scope] 가 있으면 범위 칸이 [value] 인 행의 파일만 남기고, 없으면 메뉴 전체를 뺀다 (docs/21. 파일 저장.md §11-1-1) */
data class AttachmentLimit(
    val menu: String,
    val scope: Menu.Scope? = null,
    val value: String = "",
) {
    /** `bo_attachment` 조회의 WHERE 에 붙인다. `r.` 이 없으면 업무 표에 없는 칸 이름이 바깥 `bo_attachment` 의 칸으로 읽힌다 */
    val sql: String
        get() = if (scope == null) " AND menu <> ?" else " AND (menu <> ? OR number IN (SELECT r.number FROM ${scope.table} r WHERE r.${scope.column} = ?))"

    val args: List<String> get() = if (scope == null) listOf(menu) else listOf(menu, value)
}

/** 글의 첨부 목록 한 줄 — 이름은 개인정보 모양을 가린 값이다. 원문 이름은 내려받을 때(사유 · 감사 기록)만 나간다 */
data class AttachmentRow(
    val id: String,
    val name: String,
    val mime: String,
    val size: String,
    val scan: String,
    val createdAt: String,
    val createdBy: String,
)

/**
 * 업무 행에 붙는 첨부 파일 — 저장 위치 `uploads/<메뉴>/<업무 번호>/<난수>.bin` (docs/21. 파일 저장.md §1).
 * 메뉴 · 번호는 생성 코드가 권한과 데이터 범위를 확인한 뒤 넘긴다. 파일 이름은 경로에 쓰지 않는다.
 */
@Component
class Attachments(
    private val jdbc: JdbcClient,
    private val upload: UploadCipher,
    private val inspector: AttachmentInspector,
    private val types: UploadTypeSettings,
    private val scanner: ObjectProvider<FileScanner>,
    props: BackofficeProperties,
) {
    private val log = LoggerFactory.getLogger(Attachments::class.java)
    private val crypto = FileCrypto(upload.cipher)
    private val root: Path = Path.of(props.upload.dir).toAbsolutePath().normalize()
    private val uploads = Semaphore(AttachmentLimits.MAX_CONCURRENT)
    private val downloads = Semaphore(AttachmentLimits.MAX_CONCURRENT)
    private val heldBy = java.util.concurrent.ConcurrentHashMap<String, Int>()

    init {
        if (scanner.ifAvailable == null) log.warn("!!! 파일 악성코드 검사 경고 — 검사기가 연결되지 않았다. 업로드 파일을 검사 없이 UNSCANNED 로 저장한다 (docs/21. 파일 저장.md §9-4)")
    }

    fun save(
        menu: String,
        number: String,
        file: MultipartFile,
        req: HttpServletRequest,
    ): AttachmentRow {
        // 값은 본문으로만 받는다 (docs/02. API 규칙.md §1-4)
        if (req.queryString != null) throw ApiException.invalid("요청 형식이 올바르지 않습니다.")
        if (file.isEmpty) throw ApiException.invalid("빈 파일은 올릴 수 없습니다.")
        if (file.size > AttachmentLimits.MAX_FILE_BYTES) throw ApiException(413, "TOO_LARGE", "파일은 30MB 까지 올릴 수 있습니다.", "INVALID")
        val name = cleanName(file.originalFilename)
        checkItemLimits(menu, number, file.size)
        // 검사는 트랜잭션 밖에서 [prepare] 가 끝냈다. 같은 이름 · 같은 바이트 · 같은 허용 형식일 때만 그 결과를 쓴다 — 아니면 받지 않는다 (fail-closed)
        val raw = file.bytes
        val done = req.getAttribute(PREPARED) as? Prepared
        if (done == null || done.name != name || !done.sha384.contentEquals(Digests.sha384(raw)) || done.types != types.enabled()) {
            throw AttachmentLimits.busy()
        }
        val (checked, scan) = done.outcome.getOrThrow()
        return slot(uploads) {
            val id = Randoms.bytes(ID_BYTES).toHexString()
            val (stored, fileKey) = crypto.seal(id, checked.bytes)
            val rel = "$menu/$number/$id.bin"
            write(id, rel, stored)
            afterTx(onCommit = false) { remove(rel) }
            val actor = RequestContext.of(req).actor
            jdbc
                .sql(
                    "INSERT INTO bo_attachment (id, menu, number, stored_path, name, mime, size, sha256, sha384, scan, file_key, created_at, created_by) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, '', ?, ?, ?, ${DbTime.NOW}, ?)",
                ).params(
                    id,
                    menu,
                    number,
                    rel,
                    crypto.encryptName(id, name),
                    checked.mime,
                    checked.bytes.size.toLong(),
                    Digests.sha384(stored).toHexString(),
                    scan,
                    fileKey,
                    actor,
                ).update()
            // 파일 이름에 개인정보가 들어갈 수 있어 감사 로그에 남기지 않는다
            RequestContext.of(req).requestBody = linkedMapOf("menu" to menu, "number" to number, "id" to id, "mime" to checked.mime, "scan" to scan)
            list(menu, number).first { it.id == id }
        }
    }

    /**
     * 내용 검사 · 악성코드 검사를 트랜잭션 밖에서 미리 한다 — ApiFilter 가 트랜잭션을 열기 전에 부른다 (docs/21. 파일 저장.md §5-13).
     * 결과(거절 포함)는 요청에 남기고 [save] 가 같은 자리에서 쓴다. [save] 가 검사 전에 거절할 요청(주소 값 · 빈 파일 · 크기 · 이름)은 검사하지 않는다
     */
    fun prepare(req: HttpServletRequest) {
        if (req.queryString != null) return
        val file =
            try {
                StandardMultipartHttpServletRequest(req).getFile("file")
            } catch (_: MultipartException) {
                null
            } ?: return
        if (file.isEmpty || file.size > AttachmentLimits.MAX_FILE_BYTES) return
        val name = runCatching { cleanName(file.originalFilename) }.getOrNull() ?: return
        val raw = file.bytes
        val enabled = types.enabled()
        val outcome =
            runCatching {
                slot(uploads) {
                    val checked = inspector.inspect(name, raw, enabled)
                    checked to scan(checked.bytes)
                }
            }
        req.setAttribute(PREPARED, Prepared(name, Digests.sha384(raw), enabled, outcome))
    }

    private class Prepared(
        val name: String,
        val sha384: ByteArray,
        val types: Set<UploadType>,
        val outcome: Result<Pair<AttachmentInspector.Checked, String>>,
    )

    /**
     * 글 하나의 파일 수 · 합계 — 넘으면 거절한다. 쓰기 트랜잭션(BEGIN IMMEDIATE) 안에서 세므로 동시에 올려도 넘지 않는다.
     * 합계는 평문 크기로 센다 — 검사 뒤 크기가 바뀌는 파일(그림 다시 인코딩)도 올린 크기 기준으로 먼저 거른다
     */
    private fun checkItemLimits(
        menu: String,
        number: String,
        adding: Long,
    ) {
        val (count, bytes) =
            jdbc
                .sql("SELECT COUNT(*), COALESCE(SUM(size), 0) FROM bo_attachment WHERE menu = ? AND number = ?")
                .params(menu, number)
                .query { rs, _ -> rs.getInt(1) to rs.getLong(2) }
                .single()
        if (count >= AttachmentLimits.MAX_FILES_PER_ITEM) {
            throw ApiException.invalid("글 하나에는 파일을 ${AttachmentLimits.MAX_FILES_PER_ITEM}개까지 올릴 수 있습니다.")
        }
        if (bytes + adding > AttachmentLimits.MAX_ITEM_BYTES) {
            throw ApiException.invalid("글 하나의 파일은 모두 합쳐 ${AttachmentLimits.MAX_ITEM_BYTES / MB}MB 까지 올릴 수 있습니다.")
        }
    }

    /** 글마다 첨부 수 — 목록 한 쪽을 한 번에 센다. 이름을 풀지 않는다 */
    fun counts(
        menu: String,
        numbers: Collection<String>,
    ): Map<String, Int> {
        if (numbers.isEmpty()) return emptyMap()
        val marks = numbers.joinToString(",") { "?" }
        return jdbc
            .sql("SELECT number, COUNT(*) FROM bo_attachment WHERE menu = ? AND number IN ($marks) GROUP BY number")
            .params(listOf(menu) + numbers)
            .query { rs, _ -> rs.getString(1) to rs.getInt(2) }
            .list()
            .toMap()
    }

    fun list(
        menu: String,
        number: String,
    ): List<AttachmentRow> =
        jdbc
            .sql("SELECT id, name, mime, size, scan, created_at, created_by FROM bo_attachment WHERE menu = ? AND number = ? ORDER BY created_at, id")
            .params(menu, number)
            .query { rs, _ ->
                val id = rs.getString(1)
                AttachmentRow(
                    id,
                    // 글을 볼 수 있는 모두에게 나가는 목록이다 — 이름 속 개인정보 모양(주민등록번호 · 휴대폰 · 카드 · e-mail)은 가린다 (§2-3-1)
                    PiiPatterns.redact(crypto.decryptName(id, rs.getBytes(2))).orEmpty(),
                    rs.getString(3),
                    rs.getLong(4).toString(),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                )
            }.list()

    /** 업로드 파일 관리 — [limits] 를 지난 모든 메뉴의 파일, 최근 것부터. [menu] 가 비어 있으면 전부 */
    fun page(
        menu: String,
        page: Int,
        size: Int,
        limits: List<AttachmentLimit>,
    ): Pair<List<AttachmentAdminRow>, Int> {
        val where = (if (menu.isEmpty()) " WHERE 1 = 1" else " WHERE menu = ?") + limits.joinToString("") { it.sql }
        val args: List<Any> = (if (menu.isEmpty()) emptyList() else listOf(menu)) + limits.flatMap { it.args }
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_attachment$where")
                .params(args)
                .query(Int::class.java)
                .single()
        val rows =
            jdbc
                .sql("SELECT id, menu, number, name, mime, size, scan, created_at, created_by FROM bo_attachment$where ORDER BY created_at DESC, id LIMIT ? OFFSET ?")
                .params(args + listOf(size, (page.coerceAtLeast(1) - 1) * size))
                .query { rs, _ ->
                    val id = rs.getString(1)
                    AttachmentAdminRow(
                        id,
                        rs.getString(2),
                        rs.getString(3),
                        crypto.decryptName(id, rs.getBytes(4)),
                        rs.getString(5),
                        rs.getLong(6).toString(),
                        rs.getString(7),
                        rs.getString(8),
                        rs.getString(9),
                    )
                }.list()
        return rows to total
    }

    /** 첨부가 한 건이라도 있는 메뉴의 id */
    val menus: List<String> get() = jdbc.sql("SELECT DISTINCT menu FROM bo_attachment").query { rs, _ -> rs.getString(1) }.list()

    /** 파일 ID 로 메뉴 · 업무 번호를 찾는다 — 없거나 [limits] 밖이면 null */
    fun locate(
        id: String,
        limits: List<AttachmentLimit>,
    ): Pair<String, String>? =
        jdbc
            .sql("SELECT menu, number FROM bo_attachment WHERE id = ?" + limits.joinToString("") { it.sql })
            .params(listOf(id) + limits.flatMap { it.args })
            .query { rs, _ -> rs.getString(1) to rs.getString(2) }
            .optional()
            .orElse(null)

    /** 내려받기 — 태그를 확인한 뒤에만 응답에 싣는다 (docs/21. 파일 저장.md §3-6). 사유 · 형식이 감사 로그에 남는다 */
    fun download(
        menu: String,
        q: AttachmentDownload,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val row = list(menu, q.number).firstOrNull { it.id == q.id } ?: throw ApiException.notFound()
        Downloads.declare(req, q.reason, emptyList(), row.mime, false)
        RequestContext.of(req).requestBody = linkedMapOf("menu" to menu, "number" to q.number, "id" to q.id)
        return heldUntilSent(downloads, req) {
            val stored = stored(menu, q.number, q.id) ?: throw ApiException.notFound()
            val path = resolve(stored.path)
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                log.error("첨부 파일이 디스크에 없다 — id={}", q.id)
                throw ApiException.notFound()
            }
            val plain = crypto.open(q.id, stored.fileKey, Files.readAllBytes(path))
            ResponseEntity
                .ok()
                .header(
                    HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition
                        .attachment()
                        .filename(row.name, Charsets.UTF_8)
                        .build()
                        .toString(),
                ).header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(row.mime))
                .body(plain)
        }
    }

    /** 화면에 그릴 이미지 — 업로드 때 다시 인코딩한 JPEG · PNG 만 내려준다. 호출 전에 메뉴 권한을 확인한다 */
    fun image(
        menu: String,
        ref: AttachmentRef,
        req: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val row = list(menu, ref.number).firstOrNull { it.id == ref.id && it.mime in IMAGE_TYPES } ?: throw ApiException.notFound()
        RequestContext.of(req).requestBody = linkedMapOf("menu" to menu, "number" to ref.number, "id" to ref.id)
        return heldUntilSent(downloads, req) {
            val stored = stored(menu, ref.number, ref.id) ?: throw ApiException.notFound()
            val path = resolve(stored.path)
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw ApiException.notFound()
            val plain = crypto.open(ref.id, stored.fileKey, Files.readAllBytes(path))
            ResponseEntity
                .ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .contentType(MediaType.parseMediaType(row.mime))
                .body(plain)
        }
    }

    fun delete(
        menu: String,
        ref: AttachmentRef,
        req: HttpServletRequest,
    ) {
        val rel = stored(menu, ref.number, ref.id)?.path ?: throw ApiException.notFound()
        RequestContext.of(req).requestBody = linkedMapOf("menu" to menu, "number" to ref.number, "id" to ref.id)
        // 행과 함께 파일 키가 지워진다 — 디스크에 남은 본문 암호문은 이제 풀 수 없다 (docs/21. 파일 저장.md §6-5 · §7-2)
        jdbc.sql("DELETE FROM bo_attachment WHERE id = ?").param(ref.id).update()
        afterTx(onCommit = true) {
            remove(rel)
            flushDeleted()
        }
    }

    /** 업무 행을 지울 때 부른다 — 파일은 트랜잭션이 확정된 뒤에 지운다 (docs/21. 파일 저장.md §7-2) */
    fun deleteAll(
        menu: String,
        number: String,
    ) {
        val rels =
            jdbc
                .sql("SELECT stored_path FROM bo_attachment WHERE menu = ? AND number = ?")
                .params(menu, number)
                .query(String::class.java)
                .list()
        if (rels.isEmpty()) return
        jdbc.sql("DELETE FROM bo_attachment WHERE menu = ? AND number = ?").params(menu, number).update()
        afterTx(onCommit = true) {
            rels.filterNotNull().forEach { remove(it) }
            flushDeleted()
        }
    }

    private class Stored(
        val path: String,
        val fileKey: ByteArray?,
    )

    private fun stored(
        menu: String,
        number: String,
        id: String,
    ): Stored? =
        jdbc
            .sql("SELECT stored_path, file_key FROM bo_attachment WHERE id = ? AND menu = ? AND number = ?")
            .params(id, menu, number)
            .query { rs, _ -> Stored(rs.getString(1), rs.getBytes(2)) }
            .optional()
            .orElse(null)

    /**
     * 지운 행이 DB 파일에 남지 않게 한다 — secure_delete 가 지운 바이트를 0 으로 덮은 쪽을 본 파일로 옮기고, 지우기 전 내용이 든 WAL 을 비운다.
     * 다른 연결이 읽는 중이면 다 옮기지 못할 수 있다 — 다음 지우기 · 자동 체크포인트가 마저 옮긴다
     */
    private fun flushDeleted() {
        runCatching { jdbc.sql("PRAGMA wal_checkpoint(TRUNCATE)").query { rs, _ -> rs.getInt(1) }.list() }
            .onFailure { log.warn("지운 첨부의 WAL 비우기 실패: {}", it.javaClass.simpleName) }
    }

    /**
     * 2026-12-17 전 줄의 `sha384` 를 채운다 — 디스크의 암호문을 읽어 SHA-384 를 낸다 (CNSA 2.0, V29).
     * 파일이 없는 줄은 건너뛰고 로그에 남긴다. @return 채운 줄 수
     */
    internal fun fillSha384(): Int {
        val rows =
            jdbc
                .sql("SELECT id, stored_path FROM bo_attachment WHERE sha384 IS NULL")
                .query { rs, _ -> rs.getString(1) to rs.getString(2) }
                .list()
        var done = 0
        for ((id, rel) in rows) {
            val path = resolve(rel)
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                log.error("첨부 파일이 디스크에 없다 — SHA-384 를 채우지 못했다. id={}", id)
                continue
            }
            done += jdbc.sql("UPDATE bo_attachment SET sha384 = ? WHERE id = ? AND sha384 IS NULL").params(Digests.sha384(Files.readAllBytes(path)).toHexString(), id).update()
        }
        return done
    }

    /**
     * 옛 방식(공용 키로 본문 암호화) 파일을 파일 키 방식으로 바꾼다. 본문 머리 2바이트로 가린다 — DB 와 디스크 중 어느 쪽에서 멈춰도 다음에 다시 한다.
     * DB 에 새 파일 키를 먼저 쓰고 본문을 바꾼다 — 그 사이에 멈추면 본문은 옛 방식이라 여전히 공용 키로 풀린다
     * @return 바꾼 파일 수
     */
    internal fun convertLegacy(): Int {
        val rows =
            jdbc
                .sql("SELECT id, stored_path FROM bo_attachment")
                .query { rs, _ -> rs.getString(1) to rs.getString(2) }
                .list()
        var done = 0
        for ((id, rel) in rows) {
            val path = resolve(rel)
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                log.error("첨부 파일이 디스크에 없다 — 파일 키로 바꾸지 못했다. id={}", id)
                continue
            }
            if (FileCrypto.isFileKeyBody(Files.newInputStream(path).use { it.readNBytes(AesGcmCipher.KID_BYTES) })) continue
            val plain = crypto.openLegacy(id, Files.readAllBytes(path))
            val (stored, fileKey) = crypto.seal(id, plain)
            plain.fill(0)
            jdbc.sql("UPDATE bo_attachment SET file_key = ?, sha384 = ? WHERE id = ?").params(fileKey, Digests.sha384(stored).toHexString(), id).update()
            // 있는 파일을 `.tmp/` 를 거쳐 한 번에 바꾼다
            write(id, rel, stored)
            done++
        }
        if (done > 0) flushDeleted()
        return done
    }

    /**
     * 공용 키를 바꾼 뒤 옛 키로 감싼 파일 키 · 이름을 새 키로 다시 감싼다 — 파일 본문은 건드리지 않는다 (docs/21. 파일 저장.md §3-7)
     * @return 칸마다 다시 감싼 수
     */
    internal fun rewrap(): Map<String, Int> {
        val active = "%04X".format(upload.cipher.activeKid)
        val counts = linkedMapOf<String, Int>()
        for (column in listOf(FileCrypto.KEY_COLUMN, FileCrypto.NAME_COLUMN)) {
            val rows =
                jdbc
                    .sql("SELECT id, $column FROM bo_attachment WHERE $column IS NOT NULL AND hex(substr($column, 1, 2)) <> ?")
                    .param(active)
                    .query { rs, _ -> rs.getString(1) to rs.getBytes(2) }
                    .list()
            for ((id, old) in rows) jdbc.sql("UPDATE bo_attachment SET $column = ? WHERE id = ?").params(crypto.rewrap(column, id, old), id).update()
            if (rows.isNotEmpty()) counts[column] = rows.size
        }
        if (counts.isNotEmpty()) flushDeleted()
        return counts
    }

    private fun scan(bytes: ByteArray): String {
        val s = scanner.ifAvailable ?: return UNSCANNED
        val clean =
            runCatching { s.isClean(bytes) }.getOrElse { e ->
                log.error("악성코드 검사기 오류 — 업로드를 거절한다", e)
                throw ApiException(503, "SCAN_FAILED", "파일 검사를 하지 못해 올리지 않았습니다. 잠시 뒤 다시 시도하세요.", "INVALID")
            }
        if (!clean) throw ApiException.invalid("악성코드가 발견되어 올리지 않았습니다.")
        return "CLEAN"
    }

    /** 받는 중인 파일은 `.tmp/` 에 암호문으로만 두고, 다 쓰면 한 번에 옮긴다 (§2-7) */
    private fun write(
        id: String,
        rel: String,
        stored: ByteArray,
    ) {
        val target = resolve(rel)
        val tmpDir = root.resolve(".tmp")
        Files.createDirectories(tmpDir, *DIR_MODE)
        Files.createDirectories(target.parent, *DIR_MODE)
        val tmp = tmpDir.resolve("$id.tmp")
        Files.createFile(tmp, *FILE_MODE)
        try {
            Files.write(tmp, stored)
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun remove(rel: String) {
        try {
            val path = resolve(rel)
            Files.deleteIfExists(path)
            // 비어 있는 번호 폴더는 지운다. 메뉴 폴더는 남긴다
            val dir = path.parent
            if (dir != root && Files.isDirectory(dir) && Files.list(dir).use { !it.findAny().isPresent }) Files.deleteIfExists(dir)
        } catch (e: java.io.IOException) {
            log.error("첨부 파일을 지우지 못했다 — 경로={}", rel, e)
        }
    }

    private fun resolve(rel: String): Path {
        val path = root.resolve(rel).normalize()
        check(path.startsWith(root) && path != root) { "uploads 밖의 경로다" }
        return path
    }

    private fun afterTx(
        onCommit: Boolean,
        action: () -> Unit,
    ) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            if (onCommit) action()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if ((status == TransactionSynchronization.STATUS_COMMITTED) == onCommit) action()
                }
            },
        )
    }

    private inline fun <T> slot(
        gate: Semaphore,
        work: () -> T,
    ): T {
        if (!gate.tryAcquire()) throw AttachmentLimits.busy()
        try {
            return work()
        } finally {
            gate.release()
        }
    }

    /**
     * 내려받기 자리 — 응답을 다 내보낼 때까지 쥐고 있는다. 처리기가 끝날 때 놓으면 평문(최대 30MB)이 응답 버퍼에 남아
     * 느리게 받는 연결 수만큼 메모리를 잡는다
     */
    private inline fun <T> heldUntilSent(
        gate: Semaphore,
        req: HttpServletRequest,
        work: () -> T,
    ): T {
        val ctx = RequestContext.current(req)
        // 한 계정은 자리 하나까지 — 느리게 받는 한 사람이 서버의 내려받기 자리를 모두 잡지 못하게 (보안 스캔, 2026-12-11)
        val who = ctx?.actor
        if (who != null && !AccountSlots.take(heldBy, who)) throw AttachmentLimits.busy()
        val held = SlotDeadline.take(gate)
        if (held == null) {
            if (who != null) AccountSlots.give(heldBy, who)
            throw AttachmentLimits.busy()
        }
        if (ctx == null) {
            try {
                return work()
            } finally {
                held.release()
            }
        }
        // runAfterResponse 는 등록한 일을 한 번만 돌린다 — 처리기가 실패해도 응답 뒤에 반납된다
        ctx.afterResponse {
            held.release()
            if (who != null) AccountSlots.give(heldBy, who)
        }
        return work()
    }

    private fun cleanName(raw: String?): String {
        val name = raw.orEmpty().trim()
        if (name.isEmpty() || name.length > MAX_NAME) throw ApiException.invalid("파일 이름이 올바르지 않습니다.")
        // 경로 구분 글자 · Windows 금지 글자 · 제어 · 서식 글자(U+202E 등)는 잘라 내지 않고 거절한다 (§4-10, 사용자 결정 2026-12-22 — 전: 경로를 잘라 냄)
        FileNames.check(name, "")
        return name
    }

    private companion object {
        const val ID_BYTES = 16
        const val MB = 1024L * 1024
        const val MAX_NAME = 200
        const val UNSCANNED = "UNSCANNED"
        val PREPARED = Attachments::class.java.name + ".prepared"
        val IMAGE_TYPES = setOf("image/jpeg", "image/png")
        val DIR_MODE = backoffice.server.config.OwnerOnly.DIR
        val FILE_MODE = backoffice.server.config.OwnerOnly.FILE
    }
}
