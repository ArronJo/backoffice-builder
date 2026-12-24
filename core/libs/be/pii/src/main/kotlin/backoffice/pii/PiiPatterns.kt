package backoffice.pii

/**
 * 문장 속 개인정보 모양(주민 · 외국인등록번호, 휴대폰, 카드, e-mail)을 찾아 그 부분만 `<개인정보>` 로 바꾼다
 * (docs/07. 개인정보 처리.md §2-3 · docs/09. 감사 로그/01. 요구사항.md §2-7). 이름 · 주소처럼 모양이 없는 값은 잡지 못한다.
 * 업무 번호(`ORD-U261027-N000123`)는 숫자가 6자리까지만 이어져 잡히지 않는다 (docs/02. API 규칙.md §1-5).
 */
object PiiPatterns {
    // 앞뒤가 숫자가 아니어야 한다 — 더 긴 숫자의 일부를 잘못 잡지 않게.
    // 묶음 사이의 구분자는 하이픈 · 점(앞뒤 빈칸 하나씩까지) 또는 빈칸 하나 (010.1234.5678 · 010 - 1234 - 5678 · 740421 1234567)
    private const val SEP = """(?: ?[-.] ?| )?"""
    private val FILE_RRN = Regex("""(?<!\d)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])$SEP[1-8]\d{6}(?!\d)""")
    private val FILE_PHONE = Regex("""(?<!\d)(?:\+82${SEP}0?|0)1[016789]$SEP\d{3,4}$SEP\d{4}(?!\d)""")
    private val cards =
        listOf(
            Regex("""(?<!\d)\d{4}$SEP\d{4}$SEP\d{4}$SEP\d{4}(?!\d)"""),
            Regex("""(?<!\d)3[47]\d{2}$SEP\d{6}$SEP\d{5}(?!\d)"""),
        )
    private val patterns =
        listOf(
            Regex("""(?<!\d)\d{6}$SEP[1-8]\d{6}(?!\d)"""),
            // 나라 번호를 붙인 표기도 — +82-10-1234-5678 · +82 010 1234 5678
            Regex("""(?<!\d)(?:\+82$SEP)?0?1[016789]$SEP\d{3,4}$SEP\d{4}(?!\d)"""),
        ) + cards

    /**
     * 올리는 파일 이름을 거절할 개인정보가 있는가 (docs/21. 파일 저장.md §4-11). 잘못 걸리면 업무가 막히므로 [redact] 보다 좁게 본다
     * — 주민등록번호는 앞 6자리가 날짜일 때, 휴대폰은 `0` 이나 `+82` 로 시작할 때만. e-mail 은 확장자를 떼고 본다(`icon@2x.png`).
     * 파일 이름에 흔한 `_` 구분은 주민등록번호 · 휴대폰에만 본다 — 카드에도 보면 `20260101_1234_5678` 이 걸린다
     */
    fun inFileName(name: String): Boolean {
        val base = name.substringBeforeLast('.')
        val flat = String(CharArray(base.length) { narrow(base[it]) })
        val dashed = flat.replace('_', '-')
        return FILE_RRN.containsMatchIn(dashed) || FILE_PHONE.containsMatchIn(dashed) || cards.any { it.containsMatchIn(flat) } || redactEmails(base) != base
    }

    fun redact(text: String?): String? {
        if (text == null) return null
        // 전각 숫자 · 구분자는 같은 자리의 반각으로 바꿔서 찾고(길이가 같다), 가릴 때는 원문의 그 자리를 바꾼다
        val flat = if (text.any { it in WIDE }) String(CharArray(text.length) { narrow(text[it]) }) else text
        val hits = patterns.flatMap { p -> p.findAll(flat).map { it.range }.toList() }.sortedBy { it.first }
        if (hits.isEmpty()) return redactEmails(text)
        val out = StringBuilder(text.length)
        var copied = 0
        for (r in hits) {
            if (r.first < copied) {
                copied = maxOf(copied, r.last + 1)
                continue
            }
            out.append(text, copied, r.first).append(PiiMasker.REPLACEMENT)
            copied = r.last + 1
        }
        return redactEmails(out.append(text, copied, text.length).toString())
    }

    /** 전각 숫자(０ ~ ９) · 전각 하이픈 · 전각 마침표 · 전각 빈칸 → 반각 */
    private fun narrow(c: Char): Char =
        when (c) {
            in '０'..'９' -> '0' + (c - '０')
            '－', '‐', '‑', '‒', '–', '−' -> '-'
            '．' -> '.'
            '＋' -> '+'
            '　', ' ' -> ' '
            else -> c
        }

    private val WIDE = ('０'..'９').toSet() + setOf('－', '‐', '‑', '‒', '–', '−', '．', '＋', '　', ' ')

    /**
     * e-mail — `앞부분(1 ~ 64자)@도메인.최상위(영문 2자 이상)`. 정규식 대신 `@` 를 찾아 앞뒤를 직접 본다.
     * 정규식은 `@` 가 없거나 점이 되풀이되는 긴 글자열(본문 상한 1MB)에서 되돌아가며 시간을 쓴다 — 요청 하나가 서버를 붙잡는다
     */
    private fun redactEmails(text: String): String {
        var at = text.indexOf('@')
        if (at < 0) return text
        val out = StringBuilder(text.length)
        var copied = 0
        while (at >= 0) {
            var start = at
            while (start > copied && at - start < LOCAL_MAX && local(text[start - 1])) start--
            val end = if (start < at) domainEnd(text, at + 1) else -1
            if (end < 0) {
                at = text.indexOf('@', at + 1)
                continue
            }
            out.append(text, copied, start).append(PiiMasker.REPLACEMENT)
            copied = end
            at = text.indexOf('@', end)
        }
        return out.append(text, copied, text.length).toString()
    }

    /** 도메인의 끝(다음 글자 자리) — `.영문 2자 이상` 으로 끝나는 가장 긴 것. 없으면 -1 */
    private fun domainEnd(
        text: String,
        from: Int,
    ): Int {
        var run = from
        while (run < text.length && run - from < DOMAIN_MAX && domain(text[run])) run++
        // 뒤에서부터 — 점 뒤에 영문이 2자 이상 이어지는 마지막 점을 찾는다
        var letters = 0
        var i = run
        while (i < text.length && letter(text[i])) {
            letters++
            i++
        }
        var k = run - 1
        while (k > from) {
            val c = text[k]
            if (c == '.' && letters >= 2) return k + 1 + letters
            letters = if (letter(c)) letters + 1 else 0
            k--
        }
        return -1
    }

    private fun letter(c: Char) = c in 'A'..'Z' || c in 'a'..'z'

    private fun domain(c: Char) = letter(c) || c in '0'..'9' || c == '.' || c == '-'

    private fun local(c: Char) = letter(c) || c in '0'..'9' || c == '.' || c == '_' || c == '%' || c == '+' || c == '-'

    private const val LOCAL_MAX = 64
    private const val DOMAIN_MAX = 255
}
