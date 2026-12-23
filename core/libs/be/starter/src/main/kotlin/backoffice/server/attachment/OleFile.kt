package backoffice.server.attachment

/**
 * OLE 복합 문서의 목록에서 이름만 읽는다 (docs/21. 파일 저장.md §4-6-6) — 내용은 풀지 않는다.
 * 목록의 줄은 128바이트이고 언제나 128의 배수 자리에 놓인다. 줄처럼 보이는 자리를 모두 읽으므로 숨긴 이름도 빠지지 않는다
 */
internal class OleFile private constructor(
    private val raw: ByteArray,
) {
    /** 저장소 · 스트림의 이름(대문자). 맨 위 줄은 빼고 센다 */
    val names: Set<String> by lazy {
        (HEADER..raw.size - ROW step ROW).filter { raw[it + KIND].toInt() in STORAGE..STREAM }.mapTo(HashSet()) { nameAt(it) }.apply { remove("") }
    }

    private fun nameAt(row: Int): String {
        val name = String(raw, row, NAME_BYTES, Charsets.UTF_16LE)
        return name.substringBefore('\u0000').uppercase()
    }

    companion object {
        private const val MAGIC = "d0cf11e0a1b11ae1"
        private const val MAGIC_BYTES = 8
        private const val HEADER = 512
        private const val ROW = 128
        private const val NAME_BYTES = 64
        private const val KIND = 66
        private const val STORAGE = 1
        private const val STREAM = 2

        fun of(raw: ByteArray): OleFile? = if (raw.size >= HEADER + ROW && raw.copyOf(MAGIC_BYTES).toHexString() == MAGIC) OleFile(raw) else null
    }
}
