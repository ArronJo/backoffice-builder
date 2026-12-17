package backoffice.server.breach

import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.business.Business
import backoffice.server.pii.PiiCrypto
import backoffice.server.service.ServiceAuth
import backoffice.server.web.ApiException
import backoffice.server.web.Page
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/** 대상자 한 줄 — 개인정보는 응답에서 가려진다. 원문은 원문 보기 1회 권한으로만 (docs/07. 개인정보 처리.md §4) */
data class SubjectRow(
    val id: String,
    @Pii(PiiType.CUSTOMER_ID) val memberNo: String,
    @Pii(PiiType.NAME_KO) val name: String?,
    @Pii(PiiType.PHONE) val phone: String?,
    @Pii(PiiType.EMAIL) val email: String?,
    val items: List<String>,
    val notifyMethod: String?,
    val notifyResult: String?,
    val notifiedAt: String?,
)

data class SubjectDetail(
    val id: String,
    val breachNumber: String,
    val breachTitle: String,
    val breachKind: String,
    val breachState: String,
    val breachItems: List<String>,
    val deadline: String?,
    @Pii(PiiType.CUSTOMER_ID) val memberNo: String,
    @Pii(PiiType.NAME_KO) val name: String?,
    @Pii(PiiType.PHONE) val phone: String?,
    @Pii(PiiType.EMAIL) val email: String?,
    val items: List<String>,
    val notifyMethod: String?,
    val notifyResult: String?,
    val notifiedAt: String?,
    val notifyMemo: String?,
    val notifiedBy: String?,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
)

data class SubjectList(
    val number: String = "",
    /** DONE · FAILED · NONE(기록 없음) · 빈 값(전체) */
    val notify: String? = null,
    /** 회원번호로 찾기 — 같은 값만 (암호문이라 부분 일치는 못 한다) */
    @Pii(PiiType.CUSTOMER_ID) val memberNo: String? = null,
    val page: Int = 1,
    val size: Int = 10,
)

data class SubjectInput(
    @Pii(PiiType.CUSTOMER_ID) val memberNo: String = "",
    @Pii(PiiType.NAME_KO) val name: String? = null,
    @Pii(PiiType.PHONE) val phone: String? = null,
    @Pii(PiiType.EMAIL) val email: String? = null,
    /** 비우면 공지의 유출 항목 전부 */
    val items: List<String> = emptyList(),
)

data class SubjectAdd(
    val number: String = "",
    val subject: SubjectInput = SubjectInput(),
)

data class SubjectImport(
    val number: String = "",
    val rows: List<SubjectInput> = emptyList(),
    /** 이 묶음의 첫 줄이 파일에서 몇 번째 줄인가 — 오류 문구의 줄 번호에 쓴다 */
    val firstLine: String = "1",
)

data class SubjectImportResult(
    val added: Int,
    val duplicated: Int,
)

data class SubjectNotify(
    val number: String = "",
    val ids: List<String> = emptyList(),
    val method: String = "",
    val result: String = "",
    /** 한국 시간 YYYY-MM-DDTHH:mm — 비우면 지금 */
    val notifiedAt: String? = null,
    val memo: String? = null,
)

data class SubjectKey(
    val id: String = "",
)

@Component
class PiiBreachSubjects(
    private val jdbc: JdbcClient,
    private val service: ServiceAuth,
) {
    private val log = LoggerFactory.getLogger(PiiBreachSubjects::class.java)

    private val columns =
        "id, member_no, name, phone, email, items, notify_method, notify_result, notified_at, notify_memo, notified_by, " +
            "created_at, created_by, updated_at, updated_by, breach_number"

    fun page(q: SubjectList): Page<SubjectRow> {
        val where = mutableListOf("breach_number = ?")
        val params = mutableListOf<Any>(q.number)
        when (q.notify?.takeIf { it.isNotEmpty() }) {
            null -> {}

            "DONE", "FAILED" -> {
                where += "notify_result = ?"
                params += q.notify
            }

            "NONE" -> {
                where += "notify_result IS NULL"
            }

            else -> {
                throw ApiException.invalid("통지 상태가 올바르지 않습니다.")
            }
        }
        q.memberNo?.trim()?.takeIf { it.isNotEmpty() }?.let {
            val index = service.memberIndex(it) ?: throw ApiException.invalid("서비스 연동 키가 없어 회원번호로 찾을 수 없습니다.")
            where += "member_index = ?"
            params += index
        }
        val clause = where.joinToString(" AND ")
        val total =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_pii_breach_subject WHERE $clause")
                .params(params)
                .query(Long::class.java)
                .single()
        val page = q.page.coerceAtLeast(1)
        val rows =
            jdbc
                .sql("SELECT $columns FROM bo_pii_breach_subject WHERE $clause ORDER BY id LIMIT ? OFFSET ?")
                .params(params + listOf(q.size, (page - 1) * q.size))
                .query { rs, _ ->
                    SubjectRow(
                        id = rs.getLong(1).toString(),
                        memberNo = PiiCrypto.decrypt(PiiType.CUSTOMER_ID, rs.getBytes(2)),
                        name = rs.getBytes(3)?.let { PiiCrypto.decrypt(PiiType.NAME_KO, it) },
                        phone = rs.getBytes(4)?.let { PiiCrypto.decrypt(PiiType.PHONE, it) },
                        email = rs.getBytes(5)?.let { PiiCrypto.decrypt(PiiType.EMAIL, it) },
                        items = PiiBreachStore.splitItems(rs.getString(6)),
                        notifyMethod = rs.getString(7),
                        notifyResult = rs.getString(8),
                        notifiedAt = rs.getString(9),
                    )
                }.list()
        return Page(rows, page, q.size, total.toInt())
    }

    fun find(
        id: Long,
        breach: BreachDetail,
    ): SubjectDetail? =
        jdbc
            .sql("SELECT $columns FROM bo_pii_breach_subject WHERE id = ? AND breach_number = ?")
            .params(id, breach.number)
            .query { rs, _ ->
                SubjectDetail(
                    id = rs.getLong(1).toString(),
                    breachNumber = breach.number,
                    breachTitle = breach.title,
                    breachKind = breach.kind,
                    breachState = breach.state,
                    breachItems = breach.items,
                    deadline = breach.deadline,
                    memberNo = PiiCrypto.decrypt(PiiType.CUSTOMER_ID, rs.getBytes(2)),
                    name = rs.getBytes(3)?.let { PiiCrypto.decrypt(PiiType.NAME_KO, it) },
                    phone = rs.getBytes(4)?.let { PiiCrypto.decrypt(PiiType.PHONE, it) },
                    email = rs.getBytes(5)?.let { PiiCrypto.decrypt(PiiType.EMAIL, it) },
                    items = PiiBreachStore.splitItems(rs.getString(6)),
                    notifyMethod = rs.getString(7),
                    notifyResult = rs.getString(8),
                    notifiedAt = rs.getString(9),
                    notifyMemo = rs.getString(10),
                    notifiedBy = rs.getString(11),
                    createdAt = rs.getString(12),
                    createdBy = rs.getString(13),
                    updatedAt = rs.getString(14),
                    updatedBy = rs.getString(15),
                )
            }.optional()
            .orElse(null)

    /** 대상자가 속한 공지 번호 */
    fun breachOf(id: Long): String? =
        jdbc
            .sql("SELECT breach_number FROM bo_pii_breach_subject WHERE id = ?")
            .param(id)
            .query(String::class.java)
            .optional()
            .orElse(null)

    /**
     * 넣는다 — 서비스 연동 키가 있으면 같은 공지 안의 같은 회원번호는 건너뛰고 그 수를 센다.
     * 키가 없으면 같은 회원번호를 가려낼 수 없어 그대로 넣는다 (조회값은 키를 둔 뒤 기동할 때 채우며, 그때 겹치는 줄은 비워 둔다)
     */
    fun insert(
        number: String,
        rows: List<Clean>,
        actor: String,
    ): SubjectImportResult {
        val now = Business.now()
        var added = 0
        var duplicated = 0
        val seen = mutableSetOf<String>()
        for (r in rows) {
            val index = service.memberIndex(r.memberNo)
            if (index != null && (!seen.add(index) || exists(number, index))) {
                duplicated++
                continue
            }
            jdbc
                .sql(
                    "INSERT INTO bo_pii_breach_subject (breach_number, member_no, member_index, name, phone, email, items, created_at, created_by, updated_at, updated_by) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                ).params(
                    listOf(
                        number,
                        PiiCrypto.encrypt(PiiType.CUSTOMER_ID, r.memberNo),
                        index,
                        r.name?.let { PiiCrypto.encrypt(PiiType.NAME_KO, it) },
                        r.phone?.let { PiiCrypto.encrypt(PiiType.PHONE, it) },
                        r.email?.let { PiiCrypto.encrypt(PiiType.EMAIL, it) },
                        r.items.joinToString(","),
                        now,
                        actor,
                        now,
                        actor,
                    ),
                ).update()
            added++
        }
        return SubjectImportResult(added, duplicated)
    }

    private fun exists(
        number: String,
        index: String,
    ): Boolean =
        jdbc
            .sql("SELECT COUNT(*) FROM bo_pii_breach_subject WHERE breach_number = ? AND member_index = ?")
            .params(number, index)
            .query(Long::class.java)
            .single() > 0

    /** 이 공지에 적힌 가장 이른 통지 일시 — 없으면 null */
    fun firstNotifiedAt(number: String): String? =
        jdbc
            .sql("SELECT MIN(notified_at) FROM bo_pii_breach_subject WHERE breach_number = ? AND notified_at IS NOT NULL")
            .param(number)
            .query { rs, _ -> rs.getString(1) }
            .optional()
            .orElse(null)

    fun notify(
        number: String,
        ids: List<Long>,
        n: SubjectNotify,
        notifiedAt: String,
        actor: String,
    ): Int {
        val now = Business.now()
        return ids.sumOf { id ->
            jdbc
                .sql(
                    "UPDATE bo_pii_breach_subject SET notify_method = ?, notify_result = ?, notified_at = ?, notify_memo = ?, notified_by = ?, updated_at = ?, updated_by = ? " +
                        "WHERE id = ? AND breach_number = ?",
                ).params(listOf(n.method, n.result, notifiedAt, n.memo?.trim()?.takeIf { it.isNotEmpty() }, actor, now, actor, id, number))
                .update()
        }
    }

    /** 통지 기록이 없는 대상자만 지운다 — 통지한 사람은 이행 기록이라 남긴다 */
    fun delete(
        id: Long,
        number: String,
    ): Int =
        jdbc
            .sql("DELETE FROM bo_pii_breach_subject WHERE id = ? AND breach_number = ? AND notify_result IS NULL")
            .params(id, number)
            .update()

    /** 본인 조회 — 게시한(내린 것 포함) 공지 가운데 이 회원번호가 든 것. 임시저장은 보이지 않는다 */
    fun lookup(index: String): List<Pair<String, SubjectRow>> =
        jdbc
            .sql(
                "SELECT s.breach_number, s.id, s.items, s.notify_method, s.notify_result, s.notified_at FROM bo_pii_breach_subject s " +
                    "JOIN bo_pii_breach b ON b.number = s.breach_number WHERE s.member_index = ? AND b.status <> '${PiiBreachStore.DRAFT}' ORDER BY b.id DESC",
            ).param(index)
            .query { rs, _ ->
                rs.getString(1) to
                    SubjectRow(rs.getLong(2).toString(), "", null, null, null, PiiBreachStore.splitItems(rs.getString(3)), rs.getString(4), rs.getString(5), rs.getString(6))
            }.list()

    /** 서비스 연동 키를 둔 뒤 처음 기동하면 비어 있거나 옛 방식(HMAC-SHA256, 64자)인 회원번호 조회값을 채운다. 같은 공지 안에서 겹치면 그 줄은 비워 두고 로그에 남긴다 */
    @EventListener(ApplicationReadyEvent::class)
    fun fillIndex() {
        if (!service.enabled) return
        var filled = 0
        var clashed = 0
        var after = 0L
        while (true) {
            val batch =
                jdbc
                    .sql(
                        "SELECT id, member_no FROM bo_pii_breach_subject " +
                            "WHERE (member_index IS NULL OR length(member_index) <> ${ServiceAuth.INDEX_HEX_LENGTH}) AND id > ? ORDER BY id LIMIT $FILL_BATCH",
                    ).param(after)
                    .query { rs, _ -> rs.getLong(1) to rs.getBytes(2) }
                    .list()
            if (batch.isEmpty()) break
            for ((id, enc) in batch) {
                val index = service.memberIndex(PiiCrypto.decrypt(PiiType.CUSTOMER_ID, enc))
                try {
                    jdbc.sql("UPDATE bo_pii_breach_subject SET member_index = ? WHERE id = ?").params(requireNotNull(index), id).update()
                    filled++
                } catch (_: DataIntegrityViolationException) {
                    clashed++
                }
            }
            after = batch.last().first
            if (batch.size < FILL_BATCH) break
        }
        if (filled + clashed > 0) log.info("개인정보 유출 대상자 회원번호 조회값 — 채움 {}건 · 같은 공지 안 겹침으로 비워 둠 {}건", filled, clashed)
    }

    /** 검사를 마친 한 사람 */
    data class Clean(
        val memberNo: String,
        val name: String?,
        val phone: String?,
        val email: String?,
        val items: List<String>,
    )

    companion object {
        const val MAX_IMPORT = 500
        private const val FILL_BATCH = 500
        private const val MAX_MEMBER_NO = 50
        private const val MAX_NAME = 50
        private const val MAX_EMAIL = 100
        private val PHONE = Regex("^[0-9+][0-9-]{6,19}$")
        private val EMAIL = Regex("^[^@\\s]{1,64}@[^@\\s]{1,255}$")

        /**
         * 입력 검사 — 오류 문구에는 값을 넣지 않고 줄 번호 · 칸 이름만 (docs/07. 개인정보 처리.md §2-5).
         * [line] 이 null 이면 한 명 등록이다
         */
        fun clean(
            s: SubjectInput,
            breachItems: List<String>,
            line: Int?,
        ): Clean {
            val at = line?.let { "${it}번째 줄의 " } ?: ""
            val member = s.memberNo.trim()
            // 빈칸 · 폭 없는 글자가 든 번호는 받지 않는다 — 화면에는 같은 번호로 보이지만 본인 조회로는 찾히지 않는 줄이 생긴다
            val odd =
                member.any {
                    it.isWhitespace() ||
                        !backoffice.server.web.Visible
                            .has(it.toString())
                }
            if (member.isEmpty() || member.length > MAX_MEMBER_NO || odd) throw ApiException.invalid("${at}회원번호를 확인하세요. ${MAX_MEMBER_NO}자까지입니다.")
            val name = s.name?.trim()?.takeIf { it.isNotEmpty() }
            if (name != null && (name.length > MAX_NAME || name.any(Char::isISOControl))) throw ApiException.invalid("${at}이름을 확인하세요. ${MAX_NAME}자까지입니다.")
            val phone = s.phone?.trim()?.takeIf { it.isNotEmpty() }
            if (phone != null && !PHONE.matches(phone)) throw ApiException.invalid("${at}휴대폰 번호 형식이 맞지 않습니다.")
            val email = s.email?.trim()?.takeIf { it.isNotEmpty() }
            if (email != null && (email.length > MAX_EMAIL || !EMAIL.matches(email))) throw ApiException.invalid("${at}이메일 형식이 맞지 않습니다.")
            val items =
                s.items
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .distinct()
            if (items.any { it !in breachItems }) throw ApiException.invalid("${at}유출 항목이 공지의 유출 항목에 없습니다.")
            return Clean(member, name, phone, email, items.ifEmpty { breachItems })
        }
    }
}
