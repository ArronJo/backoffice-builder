package backoffice.server.attachment

import backoffice.server.web.ApiException

/**
 * CSV 의 위험한 수식 검사 (docs/21. 파일 저장.md §4-8, 보안 점검 F15 2026-12-22) — 엑셀은 CSV 칸의 수식을 계산한다.
 * 다른 프로그램을 부르는 DDE(`=cmd|' /C …'!A0`), 다른 파일 · 주소를 읽는 수식, 확장자가 csv 여도 SYLK 로 열리는 파일을 거절한다.
 * 눌러야 열리는 `HYPERLINK` 와 그림 `IMAGE` 는 받는다 — 링크는 링크로 둔다 (사용자 결정, 2026-12-23).
 * 보통 수식(`=A1+B1`)과 `-` · `+82` 처럼 기호로 시작하는 값은 받는다.
 */
internal object CsvScan {
    /** [tabs] — UTF-16 으로 저장한 파일. 엑셀은 이것을 탭으로 나눈다 */
    fun check(
        raw: ByteArray,
        tabs: Boolean = false,
    ) {
        // 찾는 글자가 모두 ASCII 라 바이트 그대로 읽는다 — UTF-8 · CP949 의 여러 바이트 글자에는 이 글자들이 들지 않는다
        val s = String(raw, Charsets.ISO_8859_1).removePrefix(BOM)
        if (s.startsWith("ID;", ignoreCase = true)) throw rejected()
        // 칸은 쉼표로 나눈다(한국어 Windows 의 기본). 첫 줄의 `sep=` 이 다른 글자를 정했으면 그것으로도 나눠 본다
        val chosen = SEP.find(s.take(SEP_LINE))?.groupValues?.get(1)
        for (sep in setOf(',') + chosen.orEmpty().toSet() + (if (tabs) setOf('\t') else emptySet())) cells(s, sep)
    }

    private fun cells(
        s: String,
        sep: Char,
    ) {
        var i = 0
        while (i < s.length) {
            val start = i
            if (s[i] == '"') i = quoteEnd(s, i + 1)
            while (i < s.length && s[i] != sep && s[i] != '\n' && s[i] != '\r') i++
            cell(s, start, i)
            i++
        }
    }

    /** 따옴표로 묶은 칸이 끝난 바로 뒤 — `""` 는 따옴표 글자다 */
    private fun quoteEnd(
        s: String,
        from: Int,
    ): Int {
        var i = from
        while (i < s.length) {
            if (s[i] != '"') {
                i++
            } else if (i + 1 < s.length && s[i + 1] == '"') {
                i += 2
            } else {
                return i + 1
            }
        }
        return i
    }

    private fun cell(
        s: String,
        start: Int,
        end: Int,
    ) {
        var p = start
        while (p < end && (s[p] <= ' ' || s[p] == '"')) p++
        if (p >= end || s[p] !in "=+-@") return
        val f = s.substring(p, end)
        val item = f.lastIndexOf('!')
        // DDE — 프로그램|주제!항목
        if (f.indexOf('|') in 0 until item) throw rejected()
        // 다른 파일 · 주소 — '경로[파일]시트'!칸. `-` 로 시작하는 보통 글이 걸리지 않게 `=` 이 아니면 따옴표까지 본다
        val sheet = if (f[0] == '=') item else f.lastIndexOf("'!")
        if (OUTSIDE.any { f.indexOf(it) in 0 until sheet }) throw rejected()
        if (CALLS.containsMatchIn(f)) throw rejected()
    }

    private fun rejected() = ApiException.invalid("다른 프로그램을 실행하거나 외부로 연결하는 수식이 있는 CSV 는 올릴 수 없습니다.")

    private const val BOM = "\u00EF\u00BB\u00BF"
    private const val SEP_LINE = 16
    private val SEP = Regex("(?i)^\"?sep=(.)")
    private val OUTSIDE = listOf("\\\\", "://", "[")
    private val CALLS = Regex("(?i)(WEBSERVICE|RTD|CALL|REGISTER(\\.ID)?)\\s*\\(")
}
