package backoffice.server.account

import backoffice.crypto.password.PasswordHasher
import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.auth.Role
import backoffice.server.db.DbTime
import backoffice.server.db.args
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.sql.ResultSet

/** 계정 한 행 (`bo_account`) — 사용 중인 계정(잠긴 계정 포함)만 둔다 (docs/06. 사용자 관리.md §3-6) */
data class Account(
    val loginId: String,
    val passwordHash: String,
    val previousHash1: String?,
    val previousHash2: String?,
    val role: Role,
    val roleEmployeeNo: String,
    val roleDeptCode: String,
    val employeeNo: String,
    val name: String,
    val deptCode: String,
    val status: String,
    val tempPasswordExpired: Boolean,
    val passwordChangedAt: String,
    val passwordAgeDays: Long,
    val failedCount: Int,
    val failuresBeforeLogin: Int,
    val lockedReason: String?,
    val lockedAt: String?,
    val resetPending: Boolean,
    val createdAt: String,
    val createdBy: String,
    val login: LoginTrace?,
    val login2: LoginTrace?,
    val login3: LoginTrace? = null,
    /** 장기 미사용 기준 시각 — 마지막 로그인(없으면 만든 때)과 다시 세기 시작한 때(잠금 해제 · 초기화) 중 늦은 것 (docs/06. 사용자 관리.md §2-1) */
    val idleSince: String = "",
    /** [idleSince] 부터 지난 날수 — DB 시각으로 센다 */
    val idleDays: Long = 0,
) {
    /** 등급을 줄 때의 사번 · 부서 코드가 지금 값과 같을 때만 등급이 살아 있다 (docs/05. 계정 그룹.md §3-15) */
    val roleValid: Boolean get() = roleEmployeeNo == employeeNo && roleDeptCode == deptCode

    fun snapshot() =
        AccountDto(
            loginId,
            role.name,
            employeeNo,
            name,
            deptCode,
            status,
            lockedReason,
            lockedAt,
            passwordChangedAt,
            createdAt,
            createdBy,
            roleEmployeeNo,
            roleDeptCode,
        )

    companion object {
        const val STATUS_ISSUED = "ISSUED"
        const val STATUS_CHANGED = "CHANGED"

        /** primary-owner 전용 부서 코드 — 다른 계정은 쓸 수 없다 (docs/05. 계정 그룹.md §2-4) */
        const val PRIMARY_OWNER_DEPT = "PRIMARY-OWNER"
        const val MAX_FAILURES = 5

        /** 잠금 사유 — `locked_reason` 값이자 감사 로그 `ACCOUNT_LOCK` 의 `reason` (docs/09. 감사 로그/02. 레코드.md §2-26) */
        const val LOCK_FAILED = "FAILED"
        const val LOCK_DORMANT = "DORMANT"
        const val LOCK_ADMIN = "ADMIN"

        /** 지운 계정의 ID 뒤에 붙이는 표시 */
        const val DELETED_MARK = " (삭제됨)"

        /** 이름 · 사번 · 부서 코드의 길이 상한 — 가입 요청 · 계정 생성 · 최초 등록에 같다 */
        const val MAX_NAME = 40
        const val MAX_CODE = 20

        /** 다른 글자 체계의 닮은 글자(키릴 А 등)를 받지 않는다 — 같은 사람의 두 계정이 다른 사번으로 보여 본인 결재 금지를 비켜 간다 (보안 점검 2026-12-22) */
        private val EMPLOYEE_NO = Regex("[A-Za-z0-9._-]+")

        fun checkLengths(
            employeeNo: String,
            name: String,
            deptCode: String,
        ) {
            if (!EMPLOYEE_NO.matches(employeeNo)) {
                throw backoffice.server.web.ApiException
                    .invalid("사번은 영문 · 숫자 · - · _ · . 만 쓸 수 있습니다.")
            }
            if (employeeNo.length > MAX_CODE || deptCode.length > MAX_CODE) {
                throw backoffice.server.web.ApiException
                    .invalid("사번 · 부서 코드는 ${MAX_CODE}자 이하로 입력하세요.")
            }
            if (name.codePointCount(0, name.length) > MAX_NAME) {
                throw backoffice.server.web.ApiException
                    .invalid("이름은 ${MAX_NAME}자 이하로 입력하세요.")
            }
        }
    }
}

/** 로그인 한 번의 흔적 — 시각 · 접속 IP · 브라우저 · OS · 나라 (docs/06. 사용자 관리.md §4-5) */
data class LoginTrace(
    val at: String,
    val ip: String?,
    val ua: String?,
    val country: String?,
)

/** 계정 정보 — 감사 로그 `account` 칸 · 화면. 비밀번호 해시는 넣지 않는다 (docs/09. 감사 로그/02. 레코드.md §1-10) */
data class AccountDto(
    val loginId: String,
    val role: String,
    val employeeNo: String,
    @Pii(PiiType.NAME_KO) val name: String,
    val deptCode: String,
    val status: String,
    val lockedReason: String?,
    val lockedAt: String?,
    val passwordChangedAt: String,
    val createdAt: String,
    val createdBy: String,
    val roleEmployeeNo: String,
    val roleDeptCode: String,
)

/**
 * 계정 표 — 바꿀 때는 바꾼 칸만 UPDATE 한다 (docs/06. 사용자 관리.md §3-8). ID 는 소문자, 유니크 제약 (§3-7).
 */
@Component
class Accounts(
    private val jdbc: JdbcClient,
) {
    private companion object {
        /** 장기 미사용 기준 시각 — 판정 · 화면이 이 식 하나를 쓴다 (docs/06. 사용자 관리.md §2-1) */
        const val IDLE_SINCE = "MAX(COALESCE(login_at, created_at), COALESCE(idle_reset_at, ''))"
    }

    private val columns =
        "login_id, password_hash, previous_hash_1, previous_hash_2, role, role_employee_no, role_dept_code, employee_no, name, dept_code, status, " +
            "temp_password_expires_at IS NOT NULL AND temp_password_expires_at <= ${DbTime.NOW}, password_changed_at, " +
            "CAST(julianday(${DbTime.NOW}) - julianday(password_changed_at) AS INTEGER), failed_count, failures_before_login, " +
            "locked_reason, locked_at, reset_pending, created_at, created_by, login_at, login_ip, login_ua, login_country, " +
            "login2_at, login2_ip, login2_ua, login2_country, login3_at, login3_ip, login3_ua, login3_country, " +
            "$IDLE_SINCE, CAST(julianday(${DbTime.NOW}) - julianday($IDLE_SINCE) AS INTEGER)"

    private fun map(
        rs: ResultSet,
        @Suppress("UNUSED_PARAMETER") n: Int,
    ) = Account(
        rs.getString(1),
        rs.getString(2),
        rs.getString(3),
        rs.getString(4),
        Role.valueOf(rs.getString(5)),
        rs.getString(6),
        rs.getString(7),
        rs.getString(8),
        rs.getString(9),
        rs.getString(10),
        rs.getString(11),
        rs.getInt(12) == 1,
        rs.getString(13),
        rs.getLong(14),
        rs.getInt(15),
        rs.getInt(16),
        rs.getString(17),
        rs.getString(18),
        rs.getInt(19) == 1,
        rs.getString(20),
        rs.getString(21),
        rs.getString(22)?.let { LoginTrace(it, rs.getString(23), rs.getString(24), rs.getString(25)) },
        rs.getString(26)?.let { LoginTrace(it, rs.getString(27), rs.getString(28), rs.getString(29)) },
        rs.getString(30)?.let { LoginTrace(it, rs.getString(31), rs.getString(32), rs.getString(33)) },
        rs.getString(34),
        rs.getLong(35),
    )

    fun find(loginId: String): Account? =
        jdbc
            .sql("SELECT $columns FROM bo_account WHERE login_id = ?")
            .param(loginId.lowercase())
            .query(::map)
            .optional()
            .orElse(null)

    fun all(): List<Account> = jdbc.sql("SELECT $columns FROM bo_account ORDER BY login_id").query(::map).list()

    fun primaryOwner(): Account? =
        jdbc
            .sql("SELECT $columns FROM bo_account WHERE role = 'PRIMARY_OWNER'")
            .query(::map)
            .optional()
            .orElse(null)

    /**
     * 계정을 만든다. [tempPasswordHours] 가 있으면 임시 비밀번호 — 상태 `발급` 과 DB 시각 기준 만료 시각 (docs/04. 비밀번호.md §5-7 · §5-8).
     * 등급을 주는 때의 사번 · 부서 코드를 함께 적는다 (docs/05. 계정 그룹.md §3-15).
     */
    fun insert(
        loginId: String,
        passwordHash: String,
        role: Role,
        employeeNo: String,
        name: String,
        deptCode: String,
        createdBy: String,
        tempPasswordHours: Int?,
    ) {
        val status = if (tempPasswordHours != null) Account.STATUS_ISSUED else Account.STATUS_CHANGED
        val expires = tempPasswordHours?.let { DbTime.plusSeconds(it * 3600L) } ?: "NULL"
        jdbc
            .sql(
                "INSERT INTO bo_account (login_id, password_hash, role, role_employee_no, role_dept_code, employee_no, name, dept_code, status, " +
                    "temp_password_expires_at, password_changed_at, created_at, created_by) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, $expires, ${DbTime.NOW}, ${DbTime.NOW}, ?)",
            ).params(loginId.lowercase(), passwordHash, role.name, employeeNo, deptCode, employeeNo, name, deptCode, status, createdBy)
            .update()
        // 막힌 ID 로 계정이 새로 만들어지면 막힘과 실패 횟수를 지운다 (docs/03. 로그인.md §2-12)
        jdbc.sql("DELETE FROM bo_unknown_login WHERE login_id = ?").param(loginId.lowercase()).update()
    }

    /** 비밀번호 실패 — 모든 입력창을 합산한다 (docs/04. 비밀번호.md §4-3). 5회면 잠근다. @return 잠겼는지 */
    fun recordFailure(loginId: String): Boolean {
        jdbc
            .sql("UPDATE bo_account SET failed_count = failed_count + 1, failures_since_login = failures_since_login + 1 WHERE login_id = ?")
            .param(loginId)
            .update()
        return jdbc
            .sql(
                "UPDATE bo_account SET locked_reason = '${Account.LOCK_FAILED}', locked_at = ${DbTime.NOW} " +
                    "WHERE login_id = ? AND failed_count >= ${Account.MAX_FAILURES} AND locked_reason IS NULL",
            ).param(loginId)
            .update() == 1
    }

    /** 로그인 성공 — 실패 횟수를 지우고 지난 로그인 뒤 실패 횟수를 대시보드용으로 옮기고, 마지막 세 번의 로그인을 민다(이번 → 전 → 전전) (06 §4-3 · 16 §2-9) */
    fun loginSucceeded(
        loginId: String,
        trace: LoginTrace,
    ) {
        jdbc
            .sql(
                "UPDATE bo_account SET failed_count = 0, failures_before_login = failures_since_login, failures_since_login = 0, " +
                    "login3_at = login2_at, login3_ip = login2_ip, login3_ua = login2_ua, login3_country = login2_country, " +
                    "login2_at = login_at, login2_ip = login_ip, login2_ua = login_ua, login2_country = login_country, " +
                    "login_at = ${DbTime.NOW}, login_ip = ?, login_ua = ?, login_country = ? WHERE login_id = ?",
            ).args(trace.ip, trace.ua, trace.country, loginId)
            .update()
    }

    fun resetFailures(loginId: String) {
        jdbc.sql("UPDATE bo_account SET failed_count = 0 WHERE login_id = ?").param(loginId).update()
    }

    /** 페퍼 kid 별 계정 수 — 지금 비밀번호 해시 기준 (docs/10. 암호화/04. 비밀번호 해시.md §4-3-1) */
    fun countByPepperKid(): Map<Int, Int> =
        jdbc
            .sql("SELECT password_hash FROM bo_account")
            .query(String::class.java)
            .list()
            .filterNotNull()
            .groupingBy { PasswordHasher.pepperKid(it) }
            .eachCount()
            .toSortedMap()

    fun updateHash(
        loginId: String,
        hash: String,
    ) {
        jdbc.sql("UPDATE bo_account SET password_hash = ? WHERE login_id = ?").params(hash, loginId).update()
    }

    /** 본인 변경 · 재설정 — 이전 해시를 밀고 상태를 `초기 비밀번호 변경 완료` 로 (docs/04. 비밀번호.md §2 · docs/06. 사용자 관리.md §4-2) */
    fun changePassword(
        loginId: String,
        newHash: String,
    ) {
        jdbc
            .sql(
                "UPDATE bo_account SET previous_hash_2 = previous_hash_1, previous_hash_1 = password_hash, password_hash = ?, " +
                    "status = '${Account.STATUS_CHANGED}', temp_password_expires_at = NULL, password_changed_at = ${DbTime.NOW}, failed_count = 0 " +
                    "WHERE login_id = ?",
            ).params(newHash, loginId)
            .update()
    }

    /** 관리자 초기화 — 임시 비밀번호, 상태 `발급` (docs/04. 비밀번호.md §5-6) */
    fun resetPassword(
        loginId: String,
        tempHash: String,
        hours: Int,
    ) {
        jdbc
            .sql(
                "UPDATE bo_account SET previous_hash_2 = previous_hash_1, previous_hash_1 = password_hash, password_hash = ?, " +
                    "status = '${Account.STATUS_ISSUED}', temp_password_expires_at = ${DbTime.plusSeconds(hours * 3600L)}, " +
                    "password_changed_at = ${DbTime.NOW}, failed_count = 0, locked_reason = NULL, locked_at = NULL, idle_reset_at = ${DbTime.NOW} WHERE login_id = ?",
            ).params(tempHash, loginId)
            .update()
        closeUnlockRequests(loginId)
    }

    fun lock(
        loginId: String,
        reason: String,
    ) = jdbc.sql("UPDATE bo_account SET locked_reason = ?, locked_at = ${DbTime.NOW} WHERE login_id = ?").params(reason, loginId).update()

    fun unlock(loginId: String): Int {
        closeUnlockRequests(loginId)
        return jdbc.sql("UPDATE bo_account SET locked_reason = NULL, locked_at = NULL, failed_count = 0, idle_reset_at = ${DbTime.NOW} WHERE login_id = ?").param(loginId).update()
    }

    /**
     * 기다리는 잠금 해제 요청을 만료로 닫는다 — 계정이 풀리거나(해제 · 초기화 · 재설정) 지워진 때.
     * 남겨 두면 나중에 다시 잠긴 계정 · 같은 ID 로 다시 만든 계정을 옛 요청으로 풀 수 있다 (docs/03. 로그인.md §2-8-1)
     */
    private fun closeUnlockRequests(loginId: String) {
        jdbc.sql("UPDATE bo_unlock_request SET status = 'EXPIRED', reviewed_at = ${DbTime.NOW} WHERE login_id = ? AND status = 'PENDING'").param(loginId).update()
    }

    /** 등급 변경 — 주는 때의 사번 · 부서 코드를 함께 적는다 (docs/05. 계정 그룹.md §3-15) */
    fun changeRole(
        loginId: String,
        role: Role,
    ): Int {
        closeAccess(loginId)
        return jdbc
            .sql("UPDATE bo_account SET role = ?, role_employee_no = employee_no, role_dept_code = dept_code WHERE login_id = ?")
            .params(role.name, loginId)
            .update()
    }

    fun delete(loginId: String): Int {
        closeAccess(loginId)
        // 같은 ID 로 다시 만든 계정에 앞사람의 설정(프로필 그림 · 닫은 팝업)이 이어지지 않게
        jdbc.sql("DELETE FROM bo_user_pref WHERE login_id = ?").param(loginId).update()
        jdbc.sql("DELETE FROM bo_dashboard_layout WHERE login_id = ?").param(loginId).update()
        jdbc.sql("DELETE FROM bo_notice_popup_state WHERE login_id = ?").param(loginId).update()
        // 접근 권한 결재의 요청 · 이력은 남기되 지운 계정의 것임을 표시한다 — ID(영문 · 숫자)와 겹칠 수 없는 꼴이라 새 계정의 조회에 걸리지 않는다
        val gone = loginId + Account.DELETED_MARK
        jdbc.sql("UPDATE bo_access_request SET requester = ? WHERE requester = ?").params(gone, loginId).update()
        jdbc.sql("UPDATE bo_access_request SET approver = ? WHERE approver = ?").params(gone, loginId).update()
        jdbc.sql("UPDATE bo_access_history SET actor = ? WHERE actor = ?").params(gone, loginId).update()
        // IP 차단 요청도 같다 — 요청자 ID 로 '내 요청' 과 '본인 요청은 다른 owner 가 확인' 을 판정한다 (모의해킹 7차, 2026-12-11).
        // 기다리는 요청은 반려로 닫는다 — 요청한 사람이 없어졌다. 반려와 같이 그 요청이 만든 차단도 푼다(메모리 사본은 10초 안에 다시 읽는다)
        jdbc
            .sql(
                "DELETE FROM bo_ip_block WHERE reason = '${backoffice.server.access.DevicesController.USER_REQUEST}' AND created_by = ? " +
                    "AND entry IN (SELECT ip FROM bo_ip_block_request WHERE requester = ? AND status = 'PENDING')",
            ).params(loginId, loginId)
            .update()
        jdbc.sql("UPDATE bo_ip_block_request SET status = 'REJECTED', reviewed_at = ${DbTime.NOW} WHERE requester = ? AND status = 'PENDING'").param(loginId).update()
        jdbc.sql("UPDATE bo_ip_block_request SET requester = ? WHERE requester = ?").params(gone, loginId).update()
        closeUnlockRequests(loginId)
        return jdbc.sql("DELETE FROM bo_account WHERE login_id = ?").param(loginId).update()
    }

    /**
     * 계정이 지워지거나 등급이 바뀔 때 그 계정의 접근 권한 결재(원문 보기 등, docs/07. 개인정보 처리.md §4-11 ~)를 닫는다 —
     * 받은 승인은 지금 끝내고, 기다리는 요청(낸 것 · 결재할 것)은 반려로 닫는다.
     * 닫지 않으면 같은 ID · 사번 · 부서로 다시 만든 계정이나 등급이 되돌아온 계정이 옛 승인을 물려받고,
     * 결재자가 없어진 요청은 영영 대기로 남아 요청자가 다시 요청하지 못한다 (모의해킹 4차, 2026-12-09)
     */
    fun closeAccess(loginId: String) {
        jdbc
            .sql("UPDATE bo_access_request SET expires_at = ${DbTime.NOW} WHERE requester = ? AND status = 'APPROVED' AND expires_at > ${DbTime.NOW}")
            .param(loginId)
            .update()
        jdbc
            .sql("UPDATE bo_access_request SET status = 'REJECTED', decided_at = ${DbTime.NOW} WHERE requester = ? AND status = 'PENDING'")
            .param(loginId)
            .update()
        closePendingApprovals(loginId)
    }

    /** 이 계정이 결재할 대기 요청을 반려로 닫는다 — 결재할 수 없게 된 때(삭제 · 등급 변경 · 관리자 잠금) */
    fun closePendingApprovals(loginId: String) {
        jdbc
            .sql("UPDATE bo_access_request SET status = 'REJECTED', decided_at = ${DbTime.NOW} WHERE approver = ? AND status = 'PENDING'")
            .param(loginId)
            .update()
    }

    /** CLI 의 primary-owner 재설정 표시를 지운다 (docs/05. 계정 그룹.md §3-2-1) */
    fun finishReset(loginId: String): Int {
        closeUnlockRequests(loginId)
        return jdbc
            .sql("UPDATE bo_account SET reset_pending = 0, locked_reason = NULL, locked_at = NULL, failed_count = 0, idle_reset_at = ${DbTime.NOW} WHERE login_id = ?")
            .param(loginId)
            .update()
    }

    /** 기준 시각([IDLE_SINCE])부터 [days] 일 넘게 지난 잠기지 않은 계정 (docs/06. 사용자 관리.md §2-1) */
    fun dormant(days: Long): List<String> =
        jdbc
            .sql(
                "SELECT login_id FROM bo_account WHERE locked_reason IS NULL " +
                    "AND $IDLE_SINCE < ${DbTime.minusDays(days)}",
            ).query(String::class.java)
            .list()
            .filterNotNull()
}
