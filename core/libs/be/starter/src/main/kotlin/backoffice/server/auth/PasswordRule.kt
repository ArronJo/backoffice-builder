package backoffice.server.auth

/**
 * 비밀번호 · ID 규칙 판정 — 이 한 곳에서만 집행한다. 비밀번호를 저장하는 모든 경로(최초 등록 · 재설정 · 본인 변경)가 부른다.
 * 비밀번호: 8 ~ 64자, 영소 · 영대 · 숫자 · 특수문자 모두, 공백 없음 (docs/04. 비밀번호.md §1).
 * ID: 5 ~ 20자, 영문 · 숫자만, 대소문자를 구분하지 않아 소문자로 바꿔 쓴다 (docs/05. 계정 그룹.md §4).
 * 새 ID 는 금지어 뒤에 숫자만 붙은 꼴(admin · admin01 · test123)을 쓸 수 없다 (§4-5) — [newIdViolation].
 * 임시 비밀번호(관리자 발급)는 서버가 만들어 규칙을 따로 거치지 않는다.
 */
object PasswordRule {
    const val MIN = 8
    const val MAX = 64

    /** 어긴 항목 목록 — 비어 있으면 통과 */
    fun violations(password: String): List<String> {
        val v = mutableListOf<String>()
        if (password.length !in MIN..MAX) v += "길이는 $MIN ~ ${MAX}자입니다."
        if (password.none { it in 'a'..'z' }) v += "영소문자를 넣으세요."
        if (password.none { it in 'A'..'Z' }) v += "영대문자를 넣으세요."
        if (password.none { it in '0'..'9' }) v += "숫자를 넣으세요."
        // 특수문자는 자판의 ASCII 기호만 친다 — 이모지 · 결합 글자 · 다른 문자의 기호 하나로 조건을 채우지 못하게 (사용자 결정, 2026-12-09)
        if (password.none { it in SPECIALS }) v += "특수문자를 넣으세요."
        if (password.any(Char::isWhitespace)) v += "공백은 쓸 수 없습니다."
        // 폭 없는 글자 · 제어문자 · 채움 글자는 화면에 보이지 않으면서 길이와 특수문자 조건을 채운다
        if (backoffice.server.web.Visible
                .hasHidden(password)
        ) {
            v += "보이지 않는 글자는 쓸 수 없습니다."
        }
        return v
    }

    /** 특수문자로 치는 글자 — ASCII 의 보이는 기호 32개 */
    const val SPECIALS = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

    private val ID = Regex("^[A-Za-z0-9]{5,20}$")

    fun normalizeId(raw: String): String = raw.trim().lowercase()

    fun idViolation(raw: String): String? = if (ID.matches(raw.trim())) null else "ID 는 영문 · 숫자 5 ~ 20자입니다."

    /**
     * 쉽게 추측되는 ID — 공격자가 먼저 대입해 보는 이름 (docs/05. 계정 그룹.md §4-5, 사용자 결정 2026-11-20).
     * 이 목록이 유일한 원본이다. 설정으로 바꾸지 않는다.
     */
    val RESERVED_IDS: Set<String> =
        setOf(
            "admin",
            "administrator",
            "root",
            "sysadmin",
            "system",
            "superuser",
            "super",
            "test",
            "tester",
            "guest",
            "user",
            "demo",
            "sample",
            "temp",
            "default",
            "manager",
            "master",
            "operator",
            "support",
            "backup",
            "anonymous",
        )

    private val RESERVED = Regex("^(${RESERVED_IDS.joinToString("|")})[0-9]*$")

    /**
     * 새로 만드는 ID 의 판정 — 계정 생성 · 최초 등록이 부른다. [idViolation] 에 더해 금지어 + 숫자 꼴을 막는다.
     * 이미 있는 계정 · 로그인에는 걸지 않는다.
     */
    fun newIdViolation(raw: String): String? = idViolation(raw) ?: if (RESERVED.matches(normalizeId(raw))) "admin · test 처럼 쉽게 추측되는 ID 는 쓸 수 없습니다. 다른 ID 를 입력하세요." else null
}

/** 사내 그룹웨어 AD — 연결 방식은 사내 정책에 맞게 업무 프로젝트가 구현해 빈으로 둔다 (docs/03. 로그인.md §5-3). 없으면 AD 로그인은 늘 실패한다 */
interface AdDirectory {
    /** 비밀번호가 맞고 사번 · 이름 · 부서 코드 · 부서명을 모두 가져왔을 때만 값을 돌려준다 (§2-6) */
    fun authenticate(
        loginId: String,
        password: String,
    ): AdUser?

    /** 퇴사 등으로 막힌 계정인가 — 일배치가 부른다 (§4-1) */
    fun isDisabled(loginId: String): Boolean

    data class AdUser(
        val employeeNo: String,
        val name: String,
        val deptCode: String,
        val deptName: String,
    )
}
