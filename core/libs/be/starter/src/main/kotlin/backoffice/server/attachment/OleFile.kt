package backoffice.server.attachment

/**
 * OLE 복합 문서의 목록에서 이름과 종류만 읽는다 (docs/21. 파일 저장.md §4-6-6 · §4-6-7) — 내용은 풀지 않는다.
 * 목록의 줄은 128바이트이고 언제나 128의 배수 자리에 놓인다. 줄처럼 보이는 자리를 모두 읽으므로 숨긴 이름도 빠지지 않는다
 */
internal class OleFile private constructor(
    private val raw: ByteArray,
) {
    /** 저장소 · 스트림의 이름(대문자). 맨 위 줄은 빼고 센다 */
    val names: Set<String> by lazy {
        (HEADER..raw.size - ROW step ROW).filter { raw[it + KIND].toInt() in STORAGE..STREAM }.mapTo(HashSet()) { nameAt(it) }.apply { remove("") }
    }

    /** 문서의 종류 — 맨 위 줄의 CLSID(파일에 적힌 순서의 16진). 맨 위 줄을 찾지 못하면 null */
    val clsid: String? by lazy {
        val shift = raw[SECTOR_SHIFT].toInt()
        val at = (u32(DIR_START) + 1) shl shift
        val found = (shift == SMALL_SECTOR || shift == LARGE_SECTOR) && at + ROW <= raw.size && raw[at.toInt() + KIND].toInt() == ROOT
        if (found) raw.copyOfRange(at.toInt() + CLSID, at.toInt() + CLSID + CLSID_BYTES).toHexString() else null
    }

    private fun nameAt(row: Int): String {
        val name = String(raw, row, NAME_BYTES, Charsets.UTF_16LE)
        return name.substringBefore('\u0000').uppercase()
    }

    private fun u32(at: Int) = (0 until Int.SIZE_BYTES).fold(0L) { v, i -> v or ((raw[at + i].toLong() and 0xFF) shl (i * Byte.SIZE_BITS)) }

    companion object {
        private const val MAGIC = "d0cf11e0a1b11ae1"
        private const val MAGIC_BYTES = 8
        private const val HEADER = 512
        private const val ROW = 128
        private const val NAME_BYTES = 64
        private const val KIND = 66
        private const val STORAGE = 1
        private const val STREAM = 2
        private const val ROOT = 5
        private const val CLSID = 80
        private const val CLSID_BYTES = 16
        private const val SECTOR_SHIFT = 30
        private const val SMALL_SECTOR = 9
        private const val LARGE_SECTOR = 12
        private const val DIR_START = 48

        fun of(raw: ByteArray): OleFile? = if (raw.size >= HEADER + ROW && raw.copyOf(MAGIC_BYTES).toHexString() == MAGIC) OleFile(raw) else null
    }
}
