package backoffice.server.auth

/**
 * 등급 안내 — 도움말 화면의 `등급 안내` 절 (docs/16. 화면.md §1-24-1). `owner` 이상에게만 응답에 담는다:
 * 등급마다 할 수 있는 일을 모은 표는 권한 구조를 드러내므로 화면이 숨기는 것으로 끝내지 않는다 (사용자 결정, 2026-12-03).
 *
 * 문구는 안내용 사본이다. 판정은 [MinRole] · `@BackofficeApi` 가 한다 — 권한을 바꾸면 여기도 함께 고친다.
 * 원본 요구사항: docs/05. 계정 그룹.md §1 · §3, docs/01. 접근 통제.md §1-5-1 · §2-4, docs/16. 화면.md §1-38.
 */
object RoleGuide {
    /**
     * [code] 는 영문 등급 이름(`approver` 등), [name] 은 한글 이름 — 화면은 [summary] 안의 [name] 에 배경을 칠한다.
     * 그래서 [summary] 에는 [name] 이 꼭 들어 있어야 한다.
     */
    data class Entry(
        val role: String,
        val code: String,
        val name: String,
        val summary: String,
        val can: List<String>,
        val cannot: List<String>,
        val grantedBy: String,
    ) {
        init {
            require(name in summary) { "등급 안내 설명에 한글 이름 '$name' 이 없습니다: $summary" }
        }
    }

    private fun codeOf(r: Role) = r.name.lowercase().replace('_', '-')

    fun all(): List<Entry> =
        listOf(
            Entry(
                Role.PRIMARY_OWNER.name,
                codeOf(Role.PRIMARY_OWNER),
                "최고 관리자",
                "시스템 전체를 책임지는 최고 관리자입니다. 한 개만 있습니다.",
                listOf(
                    "owner 가 할 수 있는 모든 일",
                    "시스템 설정 — 회원 가입 · IP 차단 켜고 끄기, 계정 정책 일수 바꾸기",
                    "접근 IP 관리 · 차단 IP 관리의 추가 · 삭제 · 풀기, IP 위치 DB 넣기",
                    "회원 가입 요청 승인 · 반려",
                    "owner 등급 주기 · 빼기",
                ),
                listOf("자기 계정의 등급 바꾸기"),
                "화면에서 주거나 뺄 수 없습니다. 최초 등록과 서버의 비상 도구로만 정합니다.",
            ),
            Entry(
                Role.OWNER.name,
                codeOf(Role.OWNER),
                "관리자",
                "계정과 권한을 관리하는 관리자입니다.",
                listOf(
                    "사용자관리 — 계정 만들기, 비밀번호 초기화, 잠금 해제, 세션 강제 종료, 등급 바꾸기(자기보다 낮은 등급만)",
                    "업무 메뉴 사용, 개인정보 원문 보기(접근 권한이 있을 때)",
                    "결재(승인 · 반려)",
                    "감사 로그 조회",
                    "접근 IP 관리 · 차단 IP 관리 · IP 위치 DB · 업로드 파일 관리 보기",
                    "도움말의 구성 버전 · SBOM · CBOM · 등급 안내 보기",
                ),
                listOf("owner 만들기", "자기와 같거나 높은 등급의 계정 건드리기", "시스템 설정", "접근 IP · 차단 IP · IP 위치 DB 바꾸기", "회원 가입 요청 승인 · 반려"),
                "primary-owner 가 줍니다.",
            ),
            Entry(
                Role.APPROVER.name,
                codeOf(Role.APPROVER),
                "결재자",
                "결재만 하는 결재자입니다.",
                listOf("결재(승인 · 반려) — 개인정보 원문 보기 접근 권한 요청 등", "개인정보 권한 관리 메뉴에서 자기에게 지정된 요청 보기"),
                listOf("업무 메뉴 사용", "개인정보 원문 보기", "사용자관리 · 감사 로그"),
                "owner 이상이 줍니다.",
            ),
            Entry(
                Role.USER.name,
                codeOf(Role.USER),
                "사용자",
                "업무를 처리하는 일반 사용자입니다. 사내 그룹웨어(AD)로 로그인한 사람은 늘 이 등급입니다.",
                listOf("업무 메뉴 사용", "개인정보 원문 보기 접근 권한 요청, 승인되면 원문 보기"),
                listOf("결재", "사용자관리 · 감사 로그 · 설정 메뉴"),
                "owner 이상이 줍니다.",
            ),
            Entry(
                Role.AUDITOR.name,
                codeOf(Role.AUDITOR),
                "감사인",
                "감사 로그만 보는 감사인입니다.",
                listOf("감사 로그 조회"),
                listOf("대시보드 · 업무 메뉴 · 결재 등 감사 로그 밖의 모든 메뉴와 기능"),
                "owner 이상이 줍니다.",
            ),
        )

    /** 모든 권한은 줄 때의 사번 · 부서 코드가 지금 값과 같을 때만 살아 있다 (docs/05. 계정 그룹.md §3-15) */
    const val COMMON_NOTE =
        "등급은 줄 때의 사번 · 부서 코드가 지금 값과 같을 때만 유효합니다. 다른 조직으로 옮기면 받은 등급과 권한이 모두 풀립니다. 등급을 주고 바꾸는 것은 자기보다 낮은 등급끼리만 할 수 있고, 자기 계정의 등급은 바꿀 수 없습니다."
}
