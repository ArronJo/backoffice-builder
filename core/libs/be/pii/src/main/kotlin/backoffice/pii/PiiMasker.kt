package backoffice.pii

/**
 * 개인정보 값 하나를 종류별로 가린다 — docs/08. 개인정보 마스킹 규칙.md §2 의 처리시스템 칸.
 * 규칙에 맞출 수 없는 값(자리 수 부족 등)은 통째로 [REPLACEMENT] 로 바꾼다 — 덜 가리는 쪽으로 틀리지 않게 (§3-2).
 */
object PiiMasker {
    const val REPLACEMENT = "<개인정보>"
    private const val MAX_EXT = 10

    /** 자리(몇 번째 글자 · 숫자)를 세어 가리는 종류 */
    private val COUNTED =
        setOf(
            PiiType.RRN,
            PiiType.FOREIGNER_RN,
            PiiType.DRIVER_LICENSE,
            PiiType.PASSPORT,
            PiiType.SECURITIES_NO,
            PiiType.BANK_ACCOUNT,
            PiiType.CARD_NO,
            PiiType.CUSTOMER_ID,
            PiiType.PHONE,
            PiiType.VETERAN_NO,
            PiiType.EMAIL,
        )

    /** 자리를 세는 값에 올 수 있는 글자 — ASCII 영문, 숫자(다른 문자의 십진 숫자 포함), 구분자 */
    private fun countable(cp: Int): Boolean = cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code || Character.isDigit(cp) || (cp < ASCII_END && cp.toChar() in "-._@+()/%: ")

    private const val ASCII_END = 0x80
    private const val PHONE_MIN = 8
    private const val PHONE_MAX = 15
    private const val CARD_MIN = 13
    private const val CARD_MAX = 19

    /** 값을 통째로 두거나 통째로 바꾸는 종류 — 자리를 세지 않는다 */
    private val WHOLE = setOf(PiiType.ADDRESS_BASE, PiiType.ADDRESS_DETAIL, PiiType.ID, PiiType.FREE_FORM)
    private val HIDDEN_TYPES = setOf(Character.FORMAT, Character.CONTROL, Character.UNASSIGNED, Character.PRIVATE_USE, Character.SURROGATE)

    fun mask(
        type: PiiType,
        value: String?,
    ): String? {
        if (value == null) return null
        if (value.isEmpty()) return value
        // 보이지 않는 글자(서식 · 제어 · 미지정)가 섞인 값은 자리를 세는 규칙이 어긋난다 — 통째로 가린다 (§3-2)
        if (type !in WHOLE && value.codePoints().anyMatch { Character.getType(it).toByte() in HIDDEN_TYPES }) return REPLACEMENT
        // 자리를 세어 가리는 종류는 정해진 글자(영문 · 숫자 · 구분자)만 받는다 — 위 첨자 · 원 숫자 · 채움 글자 · 결합 글자를 섞으면
        // 셈에서 빠지거나 자리를 밀어내 원문이 남는다 (§3-2, 모의해킹 6차 2026-12-09)
        if (type in COUNTED && !value.codePoints().allMatch(::countable)) return REPLACEMENT
        return when (type) {
            PiiType.RRN, PiiType.FOREIGNER_RN -> digitsFromEnd(value, 1, 6)
            PiiType.DRIVER_LICENSE -> digitsFromStart(value, 5, 11)
            PiiType.PASSPORT -> chars(value, 2, 9)
            PiiType.SECURITIES_NO -> digitsFromStart(value, 2, 5)
            PiiType.BANK_ACCOUNT -> digitsFromEnd(value, 2, 5)
            PiiType.CARD_NO -> card(value)
            PiiType.NAME_KO -> nameKo(value)
            PiiType.NAME_EN -> nameEn(value)
            PiiType.CUSTOMER_ID -> points(value).size.let { n -> if (n < 4) REPLACEMENT else chars(value, n - 3, n) }
            PiiType.PHONE -> phone(value)
            PiiType.VETERAN_NO -> veteran(value)
            PiiType.EMAIL -> email(value)
            PiiType.ADDRESS_BASE -> value
            PiiType.ADDRESS_DETAIL -> "***"
            PiiType.FILE_NAME -> fileName(value)
            PiiType.ID, PiiType.FREE_FORM -> REPLACEMENT
        }
    }

    /** 확장자(마지막 점 뒤 1~10자)는 남기고 앞 이름은 이름(국문)과 같이 첫 · 끝 글자만 (예: 홍*****증.jpg) */
    private fun fileName(v: String): String {
        val dot = v.lastIndexOf('.')
        val ext = if (dot > 0 && v.length - dot - 1 in 1..MAX_EXT) v.substring(dot) else ""
        val base = points(v.dropLast(ext.length))
        return when {
            base.size < 2 -> "*$ext"
            base.size == 2 -> "${text(base, 0, 1)}*$ext"
            else -> text(base, 0, 1) + "*".repeat(base.size - 2) + text(base, base.size - 1, base.size) + ext
        }
    }

    /**
     * 글자(코드 포인트) 배열 — 이모지 · 확장 한자는 UTF-16 두 칸(대리 문자 쌍)이라 칸 단위로 자르면 반쪽이 남는다.
     * 반쪽은 UTF-8 로 적을 수 없어 감사 기록을 만들지 못한다 (모의해킹 4차, 2026-12-09)
     */
    private fun points(v: String): IntArray = v.codePoints().toArray()

    private fun text(
        p: IntArray,
        from: Int,
        to: Int,
    ): String = String(p, from, to - from)

    /** from~to 번째 글자(1부터)를 가린다. 글자가 from 보다 적으면 규칙에 맞출 수 없다 */
    private fun chars(
        v: String,
        from: Int,
        to: Int,
    ): String {
        val p = points(v)
        if (p.size < from) return REPLACEMENT
        for (i in maxOf(from, 1)..minOf(to, p.size)) p[i - 1] = '*'.code
        return text(p, 0, p.size)
    }

    /** 숫자만 앞에서 세어 from~to 번째를 가린다. 하이픈 등은 건너뛴다 */
    private fun digitsFromStart(
        v: String,
        from: Int,
        to: Int,
    ): String = digits(v, from, to, fromEnd = false)

    /** 숫자만 뒤에서 세어 from~to 번째를 가린다 */
    private fun digitsFromEnd(
        v: String,
        from: Int,
        to: Int,
    ): String = digits(v, from, to, fromEnd = true)

    private fun digits(
        v: String,
        from: Int,
        to: Int,
        fromEnd: Boolean,
    ): String {
        val p = points(v)
        if (p.count(Character::isDigit) < to) return REPLACEMENT
        var n = 0
        val indices = if (fromEnd) p.indices.reversed() else p.indices
        for (i in indices) {
            if (!Character.isDigit(p[i])) continue
            n++
            if (n in from..to) p[i] = '*'.code
        }
        return text(p, 0, p.size)
    }

    /**
     * 전화번호 꼴(숫자 8 ~ 15개와 `+ - . ( )` · 빈칸)일 때만 뒤 4자리를 가린다.
     * 다른 글자가 섞이면(`010-1234-5678 (내선 1234)`) 뒤의 숫자만 가려지고 번호가 남으므로 통째로 가린다
     */
    private fun phone(v: String): String {
        val p = points(v)
        val digits = p.count(Character::isDigit)
        val shaped = digits in PHONE_MIN..PHONE_MAX && p.all { Character.isDigit(it) || it.toChar() in "+-.() " }
        return if (shaped) digitsFromEnd(v, 1, 4) else REPLACEMENT
    }

    /** 숫자만 앞에서 세어 9~12번째와 마지막 숫자를 가린다. 아멕스(15자리)도 같다 (§2 의 카드번호 설명) */
    private fun card(v: String): String {
        val p = points(v)
        val total = p.count(Character::isDigit)
        // 카드번호 꼴(숫자 13 ~ 19자리 · 붙임표 · 빈칸)이 아니면 통째로 가린다 — 숫자가 더 많으면 둘째 번호가 거의 그대로 보인다 (보안 스캔, 2026-12-11)
        if (total !in CARD_MIN..CARD_MAX || p.any { !Character.isDigit(it) && it != '-'.code && it != ' '.code }) return REPLACEMENT
        var n = 0
        for (i in p.indices) {
            if (!Character.isDigit(p[i])) continue
            n++
            if (n in 9..12 || n == total) p[i] = '*'.code
        }
        return text(p, 0, p.size)
    }

    /** 두 글자는 둘째 글자, 세 글자 이상은 첫 글자와 끝 글자를 남기고 가운데를 가린다 (예: 김*, 김*화, 을**덕, 강***잎) */
    private fun nameKo(v: String): String {
        val p = points(v)
        return when {
            p.size < 2 -> REPLACEMENT
            p.size == 2 -> "${text(p, 0, 1)}*"
            else -> text(p, 0, 1) + "*".repeat(p.size - 2) + text(p, p.size - 1, p.size)
        }
    }

    /** 첫 쉼표 · 공백 앞(성)은 남기고, 뒤의 글자는 쉼표 · 공백을 빼고 모두 가린다 (예: Kim, *******) */
    private fun nameEn(v: String): String {
        val cut = v.indexOfFirst { it == ',' || it == ' ' }
        if (cut <= 0) return REPLACEMENT
        val b = StringBuilder(v)
        for (i in cut until v.length) if (v[i] != ',' && v[i] != ' ') b.setCharAt(i, '*')
        return b.toString()
    }

    /** 마지막 하이픈 뒤 6~8자리 숫자 중 첫 번째와 마지막을 뺀 숫자를 가린다 (예: 31-4****6) */
    private fun veteran(v: String): String {
        val tail = v.substringAfterLast('-')
        if (tail.length !in 6..8 || !tail.all(::isDigitChar)) return REPLACEMENT
        val start = v.length - tail.length
        return v.substring(0, start + 1) + "*".repeat(tail.length - 2) + tail.last()
    }

    /** @ 앞의 뒤 3자리를 가린다 (예: abc***@example.com) */
    private fun email(v: String): String {
        val at = v.indexOf('@')
        if (at < 4) return REPLACEMENT
        val local = points(v.substring(0, at))
        if (local.size < 4) return REPLACEMENT
        return text(local, 0, local.size - 3) + "*".repeat(3) + v.substring(at)
    }

    /** 전각 · 아라비아 숫자 같은 다른 문자의 숫자도 숫자다 — 반각만 세면 섞어 쓴 값에서 가릴 자리가 남는다 (docs/08 §3-2) */
    private fun isDigitChar(c: Char) = Character.isDigit(c)
}
