package backoffice.server.auth

/**
 * 등급 — `primary-owner` > `owner` > `결재자` · `사용자` · `감사인` (docs/05. 계정 그룹.md §1).
 * 결재자 · 사용자 · 감사인은 서로 위아래가 없다 — 셋 다 [rank] 1 이다.
 */
enum class Role(
    val label: String,
    val rank: Int,
) {
    PRIMARY_OWNER("primary-owner", 3),
    OWNER("owner", 2),
    APPROVER("결재자", 1),
    USER("사용자", 1),
    AUDITOR("감사인", 1),
    ;

    /** [other] 를 만들거나 건드릴 수 있는가 — 자기보다 낮은 등급만 (docs/05. 계정 그룹.md §3-6) */
    fun outranks(other: Role): Boolean = rank > other.rank
}

/**
 * API 를 쓸 수 있는 가장 낮은 역할 (docs/14. 빌더 구조.md §6-1). 위아래 판단은 이 한 곳에서 한다.
 * `@BackofficeApi(minRole = [...])` 에 여럿을 적으면 하나라도 맞으면 된다.
 */
enum class MinRole(
    private val allowed: Set<Role>,
) {
    /** 사용자 · owner · primary-owner — 결재자 · 감사인은 아니다 */
    USER(setOf(Role.USER, Role.OWNER, Role.PRIMARY_OWNER)),
    OWNER(setOf(Role.OWNER, Role.PRIMARY_OWNER)),
    PRIMARY_OWNER(setOf(Role.PRIMARY_OWNER)),

    /** 결재 — 결재자 · owner · primary-owner (docs/05. 계정 그룹.md §3-14) */
    APPROVER(setOf(Role.APPROVER, Role.OWNER, Role.PRIMARY_OWNER)),

    /** 감사 로그 조회 — 감사인만 (owner 이상은 OWNER 를 함께 적는다, docs/09. 감사 로그/01. 요구사항.md §5-1) */
    AUDITOR(setOf(Role.AUDITOR)),

    /** 로그인한 누구나 */
    ANY(Role.entries.toSet()),
    ;

    fun allows(role: Role): Boolean = role in allowed
}
