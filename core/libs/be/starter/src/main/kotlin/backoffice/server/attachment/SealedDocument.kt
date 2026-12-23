package backoffice.server.attachment

/**
 * 잠긴 문서 — 안을 볼 수 없지만 받는다 (docs/21. 파일 저장.md §4-6-6, 사용자 결정 2026-12-23).
 * 잠긴 척하고 검사를 피하는 파일은 거절한다 — 잠긴 문서의 모양이면서 다른 프로그램이 그냥 열 수 있는 내용이 든 것
 */
internal object SealedDocument {
    /** 문서보안(DRM) 프로그램이 암호화한 파일 — `SCDSA00` 으로 시작한다 */
    fun isDrm(raw: ByteArray): Boolean {
        val s = String(raw, Charsets.ISO_8859_1)
        return s.startsWith(DRM) && OPENABLE.none { s.contains(it, ignoreCase = true) } && s.indexOf(ZIP_END, raw.size - ZIP_TAIL) < 0
    }

    /**
     * 암호문 속의 글자로 읽히는 토막 — 엑셀은 csv 를 앞의 표시와 상관없이 글자로 읽어 수식 검사를 거쳐야 한다.
     * 짧은 토막은 암호문에서 우연히 나온다. 다른 프로그램을 부르는 수식은 [MIN_TEXT] 자보다 길다
     */
    fun plainText(raw: ByteArray): ByteArray = TEXT.findAll(String(raw, Charsets.ISO_8859_1)).joinToString("\n") { it.value }.toByteArray(Charsets.ISO_8859_1)

    /** 비밀번호 · 권한 관리(IRM)로 암호화한 오피스 문서 — OLE 안에 암호문(`EncryptedPackage`)이 있고 옛 오피스 본문 · 매크로가 없다 */
    fun isEncryptedOffice(raw: ByteArray): Boolean {
        val names = OleFile.of(raw)?.names ?: return false
        return "ENCRYPTEDPACKAGE" in names && OPEN_PARTS.none { it in names }
    }

    /** 문서보안을 푼 파일의 끝에 프로그램이 붙이는 16바이트 표시를 뗀 것 — 표시가 없으면 그대로 */
    fun withoutMark(raw: ByteArray): ByteArray {
        val at = raw.size - MARK_BYTES
        val marked = at > 0 && raw.copyOfRange(at, raw.size).toHexString() == MARK
        return if (marked) raw.copyOf(at) else raw
    }

    private const val MIN_TEXT = 12
    private val TEXT = Regex("[\\t\\r\\n -~]{$MIN_TEXT,}")
    private const val MARK = "00534344535a50010000000000000000"
    private const val MARK_BYTES = 16
    private const val DRM = "SCDSA00"

    /** 앞에 다른 글자가 있어도 여는 프로그램이 있는 형식의 표시 — PDF · 웹 묶음 · HTML · RTF */
    private val OPENABLE = listOf("%PDF-", "MIME-Version", "<html", "{\\rtf")

    /** zip 끝 기록 — 끝에서부터 읽는 프로그램은 앞의 표시와 상관없이 zip 으로 연다 */
    private const val ZIP_END = "PK\u0005\u0006"
    private const val ZIP_TAIL = 65_557

    /** 매크로가 든 OLE 저장소의 이름 */
    val MACROS = setOf("_VBA_PROJECT", "_VBA_PROJECT_CUR", "VBA", "MACROS")

    private val OPEN_PARTS = MACROS + setOf("WORKBOOK", "BOOK", "WORDDOCUMENT", "POWERPOINT DOCUMENT")
}
