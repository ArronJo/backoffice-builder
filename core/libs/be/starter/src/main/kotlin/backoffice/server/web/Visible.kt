package backoffice.server.web

/**
 * 눈에 보이는 글자가 있는가 — 필수 칸 · 사유 · 본문의 "비어 있음" 판정.
 * 공백만 걸러서는 모자라다: 폭 없는 글자(U+200B · U+2060 · U+FEFF · U+00AD …) · 제어 글자 · 빈칸으로 보이는 채움 글자(U+3164 …)
 * 한 글자로 필수 칸을 채우면 화면에는 빈 값으로 보이면서 검사를 지난다
 */
object Visible {
    /** 글자로 치지만 화면에는 빈칸으로 보이는 것 — 한글 채움 · 반각 한글 채움 · 점자 빈칸 · 한글 초성/중성 채움 · 몽골 모음 분리 */
    private val FILLERS = setOf('ㅤ', 'ﾠ', '⠀', 'ᅟ', 'ᅠ', '᠎')

    fun has(text: String?): Boolean = text != null && text.codePoints().anyMatch(::shown)

    /**
     * 보이지 않는 글자가 하나라도 있는가(빈칸은 치지 않는다) — 비밀번호처럼 글자 하나하나가 보여야 하는 값에 쓴다.
     * 결합 글자(악센트 등)는 바탕 글자 뒤에 있을 때만 보이는 것으로 친다
     */
    fun hasHidden(text: String): Boolean {
        var base = false
        var hidden = false
        text.codePoints().forEach { cp ->
            when {
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> base = false
                mark(cp) -> if (!base) hidden = true
                shown(cp) -> base = true
                else -> hidden = true
            }
        }
        return hidden
    }

    /** 결합 글자(Mn · Me · Mc) — 혼자서는 보이지 않거나 자리를 차지하지 않는다. 변형 선택자 · 결합 자소 연결자도 여기에 든다 */
    fun mark(cp: Int): Boolean = Character.getType(cp).toByte() in MARKS

    /** 글자 단위로 본다 — 칸(UTF-16) 단위로 보면 보충 평면의 글자(태그 글자 U+E0041 등)가 대리 문자 쌍이라 늘 보이는 것으로 읽힌다 */
    private fun shown(cp: Int): Boolean =
        !Character.isWhitespace(cp) &&
            !Character.isSpaceChar(cp) &&
            !Character.isISOControl(cp) &&
            cp !in FILLER_POINTS &&
            Character.getType(cp).toByte() !in INVISIBLE_TYPES

    /** 보충 평면 등 Char 하나로 못 적는 채움 글자 — 음악 기호 빈 음표 머리(U+1D159) · 개체 자리 표시(U+FFFC) (모의해킹 6차 판단, 사용자 결정 2026-12-10) */
    private val FILLER_POINTS = FILLERS.map { it.code }.toSet() + setOf(0x1D159, 0xFFFC)

    private val MARKS = setOf(Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK)

    /** 서식(Cf) · 줄/문단 구분 · 미지정 · 사용자 정의 영역 · 제어 · 짝 없는 대리 문자 · 결합 글자 */
    private val INVISIBLE_TYPES =
        setOf(
            Character.FORMAT,
            Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR,
            Character.UNASSIGNED,
            Character.PRIVATE_USE,
            Character.CONTROL,
            Character.SURROGATE,
        ) + MARKS
}
