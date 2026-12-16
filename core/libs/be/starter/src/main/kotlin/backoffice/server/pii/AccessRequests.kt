package backoffice.server.pii

import backoffice.server.auth.SessionInfo
import backoffice.server.db.DbTime
import backoffice.server.db.args
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/**
 * 결재로 받는 접근 권한 — 원문 보기(`PII_VIEW`, 화면마다)와 `approval: true` 기능(`FEATURE`) (docs/07. 개인정보 처리.md §4-11 ~ §4-21 · docs/14. 빌더 구조.md §6-6).
 * 승인부터 90일, 받은 사람의 사번 · 부서 코드가 지금 값과 같을 때만 쓸 수 있다 (§4-14 · docs/05. 계정 그룹.md §3-15).
 * 쓸 때마다 만료를 확인하므로 지우는 배치는 따로 두지 않는다.
 */
@Component
class AccessRequests(
    private val jdbc: JdbcClient,
) {
    enum class Kind { PII_VIEW, FEATURE }

    fun hasValid(
        kind: Kind,
        target: String,
        s: SessionInfo,
    ): Boolean =
        jdbc
            .sql(
                "SELECT COUNT(*) FROM bo_access_request WHERE requester = ? AND kind = ? AND target = ? AND status = 'APPROVED' " +
                    "AND expires_at > ${DbTime.NOW} AND requester_employee_no = ? AND requester_dept_code = ?",
            ).params(s.loginId, kind.name, target, s.employeeNo, s.deptCode)
            .query(Long::class.java)
            .single() > 0

    /** 승인된 적은 있으나 90일이 지난 권한이 있는가 — "권한이 만료되었습니다" 안내용 (§6-7) */
    fun hasExpired(
        kind: Kind,
        target: String,
        s: SessionInfo,
    ): Boolean =
        jdbc
            .sql("SELECT COUNT(*) FROM bo_access_request WHERE requester = ? AND kind = ? AND target = ? AND status = 'APPROVED' AND expires_at <= ${DbTime.NOW}")
            .params(s.loginId, kind.name, target)
            .query(Long::class.java)
            .single() > 0

    fun hasPending(
        kind: Kind,
        target: String,
        requester: String,
    ): Boolean =
        jdbc
            .sql("SELECT COUNT(*) FROM bo_access_request WHERE requester = ? AND kind = ? AND target = ? AND status = 'PENDING'")
            .params(requester, kind.name, target)
            .query(Long::class.java)
            .single() > 0

    /** 이 메뉴의 업무 기록 (§4-19) — 감사 로그와 다른 기능이다 */
    fun history(
        requestId: Long?,
        event: String,
        actor: String,
        target: String,
        detail: String,
    ) {
        jdbc
            .sql("INSERT INTO bo_access_history (request_id, event, actor, target, detail, at) VALUES (?, ?, ?, ?, ?, ${DbTime.NOW})")
            .args(requestId, event, actor, target, detail)
            .update()
    }
}
