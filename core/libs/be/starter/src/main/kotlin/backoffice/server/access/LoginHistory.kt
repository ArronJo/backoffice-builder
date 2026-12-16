package backoffice.server.access

import backoffice.server.db.DbTime
import backoffice.server.db.args
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/**
 * 계정의 최근 로그인 성공 기록 — 감사 로그에서 읽는다. 디바이스 관리(docs/01. 접근 통제.md §2-9)와
 * 대시보드 내 정보의 "평소와 다른 로그인" 판정(docs/16. 화면.md §2-9)이 함께 쓴다.
 */
@Component
class LoginHistory(
    private val jdbc: JdbcClient,
) {
    data class Login(
        val at: String,
        val ip: String,
        val browser: String?,
        val os: String?,
        val device: String?,
    )

    /**
     * 최근 [DAYS]일 내 로그인 성공. 로그인 기록의 "누가" 는 접속 IP 라 ID 는 레코드에서 읽는다 (docs/09. 감사 로그/02. 레코드.md §1-2-1).
     * 체인으로 옮기기 전의 대기 표(`bo_audit_outbox`, 2초마다 옮긴다)도 함께 읽는다 — 방금 한 로그인이 빠지지 않게.
     */
    fun recent(loginId: String): List<Login> {
        val cols = "json_extract(record, '$.client.ip'), json_extract(record, '$.client.browser'), json_extract(record, '$.client.os'), json_extract(record, '$.client.device')"
        // 앞뒤 빈칸을 뗀다 — 다듬기 전에 쌓인 기록에는 친 그대로의 ID 가 있다
        // 계정을 만든 뒤의 기록만 — 지운 ID 로 다시 만든 계정에 앞사람의 로그인 기기가 보이지 않게
        // 계정 행이 없는 AD 로그인은 그 ID 의 마지막 계정 삭제 기록 뒤부터 — 지운 로컬 계정의 기기 · IP 가 같은 ID 의 AD 사용자에게 보이지 않게 (보안 스캔, 2026-12-11)
        val born =
            "COALESCE((SELECT created_at FROM bo_account WHERE login_id = ?), " +
                "(SELECT MAX(occurred_at) FROM bo_audit_chain WHERE action = '/api/users/delete' AND result = 'SUCCESS' " +
                "AND lower(json_extract(record, '$.account.loginId')) = ?), '')"
        val who = "lower(trim(COALESCE(json_extract(record, '$.account.loginId'), json_extract(record, '$.request.loginId')))) = ?"
        val since = DbTime.minusDays(DAYS)
        return jdbc
            .sql(
                "SELECT occurred_at, $cols FROM bo_audit_chain WHERE action = 'LOGIN' AND result = 'SUCCESS' AND occurred_at > $since AND occurred_at > $born AND $who " +
                    "UNION ALL SELECT json_extract(record, '$.occurredAt'), $cols FROM bo_audit_outbox " +
                    "WHERE json_extract(record, '$.action') = 'LOGIN' AND json_extract(record, '$.result') = 'SUCCESS' " +
                    "AND json_extract(record, '$.occurredAt') > $since AND json_extract(record, '$.occurredAt') > $born AND $who",
            ).args(*Array(6) { loginId.lowercase() })
            .query { rs, _ -> rs.getString(2)?.let { Login(rs.getString(1), it, rs.getString(3), rs.getString(4), rs.getString(5)) } }
            .list()
            .filterNotNull()
    }

    /**
     * 직전 로그인이 평소와 다른가 — 직전 로그인의 IP · 브라우저 · OS 가운데 최근 [DAYS]일의 **다른** 로그인에
     * 한 번도 나온 적 없는 것의 이름(`IP` · `브라우저` · `OS`). 브라우저 · OS 는 버전을 떼고 이름만 견준다 — 업데이트로 버전이 바뀐 것은 평소와 같다.
     * 직전 로그인 자신도 기록에 있으므로 같은 값이 한 번뿐이면 처음 본 값이다. 견줄 다른 로그인이 없으면 빈 목록.
     */
    fun unusual(
        loginId: String,
        ip: String?,
        browser: String?,
        os: String?,
    ): List<String> {
        val all = recent(loginId)
        if (all.size < 2) return emptyList()

        fun firstSeen(
            mine: String?,
            pick: (Login) -> String?,
        ) = mine != null && all.count { pick(it) == mine } <= 1
        return listOfNotNull(
            "IP".takeIf { firstSeen(ip) { it.ip } },
            "브라우저".takeIf { firstSeen(nameOf(browser)) { nameOf(it.browser) } },
            "OS".takeIf { firstSeen(nameOf(os)) { nameOf(it.os) } },
        )
    }

    companion object {
        /** 보여 주고 견주는 로그인 기록 기간 */
        const val DAYS = 90L

        private val VERSION = Regex("""\s+[\d._]+$""")

        /** `Chrome 157.0.7390.54` → `Chrome`, `Mac OS 26.1` → `Mac OS` */
        fun nameOf(v: String?): String? = v?.replace(VERSION, "")?.takeIf { it.isNotBlank() }
    }
}
