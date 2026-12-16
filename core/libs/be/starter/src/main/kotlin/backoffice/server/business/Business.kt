package backoffice.server.business

import backoffice.pii.PiiMasker
import backoffice.pii.PiiType
import backoffice.server.db.DbTime
import backoffice.server.notice.RichDoc
import backoffice.server.web.ApiException
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import tools.jackson.dataformat.csv.CsvMapper
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 생성 코드가 쓰는 도움 함수 — 입력 검사 · 업무 번호 · 시각 · CSV. 정책이 들어간 것(마스킹 등)은 공통 라이브러리 안에 있다.
 * 예외 메시지에는 입력값을 넣지 않는다 — 칸 이름과 위반 내용만 (docs/07. 개인정보 처리.md §2-5).
 */
object Business {
    enum class Type { STRING, DATE, BOOLEAN, DECIMAL, INTEGER }

    data class Column(
        val label: String,
        val pii: PiiType?,
    )

    /** 칸 하나를 검사한다. [maxLength] 0 은 제한 없음 */
    fun check(
        label: String,
        value: Any?,
        required: Boolean,
        maxLength: Int,
        type: Type,
    ) {
        if (value == null || (
                value is String &&
                    !backoffice.server.web.Visible
                        .has(value)
            )
        ) {
            if (required) throw ApiException.invalid("$label 을(를) 입력하세요.")
            return
        }
        val text = value.toString()
        if (maxLength > 0 && text.length > maxLength) throw ApiException.invalid("$label 은(는) ${maxLength}자까지입니다.")
        val ok =
            when (type) {
                Type.STRING, Type.BOOLEAN -> true

                // 표기를 먼저 본다 — LocalDate 는 +12345-01-01 을, BigDecimal 은 1e999999999 · 전각 숫자를 받는다
                Type.DATE -> DATE.matches(text) && runCatching { LocalDate.parse(text) }.isSuccess

                Type.DECIMAL -> DECIMAL.matches(text)

                Type.INTEGER -> text.matches(Regex("^-?\\d{1,18}$"))
            }
        if (!ok) throw ApiException.invalid("$label: 형식이 맞지 않습니다.")
    }

    /** 고를 수 있는 값인가 — 화면의 선택 상자를 믿지 않고 서버가 다시 본다. [multiple] 이면 쉼표로 이은 값 */
    fun checkOption(
        label: String,
        value: String?,
        allowed: Set<String>,
        multiple: Boolean,
    ) {
        if (value.isNullOrBlank()) return
        val parts = if (multiple) value.split(',') else listOf(value)
        if (parts.any { it !in allowed } || parts.distinct().size != parts.size) throw ApiException.invalid("$label: 고를 수 없는 값입니다.")
    }

    /** 에디터 칸 — 허용 목록으로 다시 만든 문서만 저장한다 (docs/22. 공지사항.md §4). [images] 는 이 행에 실제로 붙은 이미지 */
    fun richText(
        label: String,
        value: String?,
        required: Boolean,
        images: Set<String>,
    ): String? {
        if (value.isNullOrBlank()) {
            if (required) throw ApiException.invalid("$label 을(를) 입력하세요.")
            return null
        }
        val clean = RichDoc.clean(value, images)
        if (required && !clean.hasContent) throw ApiException.invalid("$label 을(를) 입력하세요.")
        return clean.text
    }

    fun notFound(): Nothing = throw ApiException.notFound()

    /** 업무 시각 — ISO 8601 UTC */
    fun now(): String = DbTime.format(Instant.now())

    fun actor(req: HttpServletRequest): String = RequestContext.of(req).actor

    enum class Scope { OWNER, DEPT }

    /** 데이터 범위의 기준값 — 요청이 아니라 세션에서 꺼낸다. 값이 비면 아무것도 맞지 않게 거절한다 (docs/02. API 규칙.md §1-6) */
    fun scopeValue(
        req: HttpServletRequest,
        scope: Scope,
    ): String {
        val s = RequestContext.of(req).sessionInfo ?: throw ApiException.denied()
        val value =
            when (scope) {
                Scope.OWNER -> s.employeeNo
                Scope.DEPT -> s.deptCode
            }
        if (value.isBlank()) throw ApiException.denied()
        return value
    }

    /**
     * 업무 번호 `AA-U<YYMMDD>-N<6자리>` — 영문 접두어 · 부분마다 영문 구분자 · 숫자는 6자리까지만 이어진다 (docs/02. API 규칙.md §1-5).
     * 세기 문자는 연도 앞 두 자리 + 1 번째 알파벳 (20xx → U). 날짜는 한국 시간. 일련번호는 [BusinessNumbers] 가 준다 — 메뉴마다 한 해 동안 이어서 센다.
     */
    fun numberHead(prefix: String): String {
        require(Regex("^[A-Z]{2,5}$").matches(prefix)) { "업무 번호 접두어는 영대문자 2 ~ 5자다" }
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        val century = 'A' + (today.year / 100 + 1) - 1
        return "$prefix-$century${today.format(DateTimeFormatter.ofPattern("yyMMdd"))}-N"
    }

    /** 본문(문서 JSON)의 앞부분 글자 — 목록에 한 줄로 보인다. 글자가 없으면 null (docs/16. 화면.md §1-35) */
    fun excerpt(
        doc: String?,
        max: Int = EXCERPT_MAX,
    ): String? =
        doc
            ?.let {
                runCatching {
                    backoffice.server.notice.RichDoc
                        .plain(it)
                }.getOrNull()
            }?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.let { if (it.length > max) it.take(max).trimEnd() + "…" else it }
            ?.ifEmpty { null }

    fun numberOf(
        head: String,
        n: Long,
    ): String {
        require(n <= MAX_SEQ) { "한 해 업무 번호를 다 썼다" }
        return head + n.toString().padStart(SEQ_DIGITS, '0')
    }

    /** 행마다 개인정보 칸의 값 개수 — 사람 수가 아니라 값의 개수다 (docs/07. 개인정보 처리.md §3-2) */
    fun piiCounts(
        columns: List<Column>,
        rows: List<List<Any?>>,
    ): Map<PiiType, Int> {
        val m = linkedMapOf<PiiType, Int>()
        columns.forEachIndexed { i, c ->
            val t = c.pii ?: return@forEachIndexed
            m[t] = (m[t] ?: 0) + rows.count { r -> r[i]?.toString()?.isNotEmpty() == true }
        }
        return m
    }

    private val csv = CsvMapper.builder().build()

    /** 한 번에 내려받는 줄 수의 상한 — 넘으면 검색 조건을 좁히게 한다 (요청 하나가 서버 메모리를 다 쓰지 못하게) */
    const val MAX_DOWNLOAD_ROWS = 50_000L

    fun checkDownloadRows(count: Long) {
        if (count > MAX_DOWNLOAD_ROWS) throw ApiException.invalid("한 번에 내려받을 수 있는 건수(50,000건)를 넘었습니다. 검색 조건을 좁혀 다시 시도하세요.")
    }

    /**
     * CSV 수식 인젝션 방어 — 엑셀이 수식 · 명령으로 읽는 글자(= + - @ 탭 CR)로 시작하는 칸 앞에 ' 를 붙여 글자로 읽게 한다
     * (OWASP CSV Injection). 숫자(-12 · +3.5)는 그대로 둔다
     */
    fun csvCell(v: String): String {
        if (v.isEmpty()) return v
        if (v[0] in CSV_FORMULA_START) return if (v.toBigDecimalOrNull() == null) "'$v" else v
        // 앞의 빈칸류 · 폭 없는 글자 · BOM 을 건너뛰고, 전각(＝ ＋ － ＠)은 반각으로 바꿔 본다 — 엑셀은 그런 칸도 수식으로 읽을 수 있다
        // (모의해킹 6차 판단, 사용자 결정 2026-12-10). 값 자체는 바꾸지 않고 ' 만 붙인다
        val shown =
            java.text.Normalizer.normalize(
                v.dropWhile { it.isWhitespace() || Character.isSpaceChar(it) || Character.getType(it).toByte() == Character.FORMAT },
                java.text.Normalizer.Form.NFKC,
            )
        return if (shown.isNotEmpty() && shown[0] in CSV_FORMULA_START && shown.toBigDecimalOrNull() == null) "'$v" else v
    }

    private const val CSV_FORMULA_START = "=+-@\t\r"

    /** CSV — 개인정보 칸은 마스킹해서 쓴다. 엑셀이 한글을 읽도록 BOM 을 붙인다 */
    fun csv(
        columns: List<Column>,
        rows: List<List<Any?>>,
    ): ByteArray {
        val lines = mutableListOf(columns.map { it.label })
        for (r in rows) {
            lines += columns.mapIndexed { i, c -> csvCell(r[i]?.toString()?.let { v -> if (c.pii != null) PiiMasker.mask(c.pii, v) else v }.orEmpty()) }
        }
        val text = csv.writeValueAsString(lines)
        return byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
    }

    private val DATE = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")

    /** 정수부 18자리 · 소수부 9자리까지, 지수 표기 없음 */
    private val DECIMAL = Regex("^-?[0-9]{1,18}(\\.[0-9]{1,9})?$")
    private const val SEQ_DIGITS = 6
    private const val EXCERPT_MAX = 120
    private const val MAX_SEQ = 999_999L
}
