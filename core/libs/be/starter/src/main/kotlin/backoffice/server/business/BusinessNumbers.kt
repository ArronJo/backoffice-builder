package backoffice.server.business

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/**
 * 업무 번호 발급 (docs/02. API 규칙.md §1-5-1). 일련번호는 **메뉴마다 한 해 동안** 이어서 센다 — 해가 바뀌면 1부터 (2026-11-25, 전: 날짜별).
 * 한 해의 마지막 일련번호를 표 `bo_number_seq`(열쇠 `접두어-세기문자+YY`, 예: BRD-U26)에 남겨, 글을 지워도 번호가 겹치거나 다시 쓰이지 않는다.
 * 그해 처음 발급할 때는 [table] 에 이미 있는 그해 가장 큰 일련번호 다음부터 — 날짜별로 세던 때 만든 번호와 겹치지 않게.
 */
@Component
class BusinessNumbers(
    private val jdbc: JdbcClient,
) {
    fun next(
        prefix: String,
        table: String,
    ): String {
        require(TABLE.matches(table)) { "표 이름이 올바르지 않다" }
        // 예: BRD-U261125-N — 날짜 부분(YYMMDD)의 앞 두 자리가 연도
        val head = Business.numberHead(prefix)
        val year = head.substring(0, prefix.length + YEAR_END)
        val n =
            jdbc
                .sql(
                    "INSERT INTO bo_number_seq (head, last) VALUES (?, " +
                        "(SELECT COALESCE(MAX(CAST(substr(number, ?) AS INTEGER)), 0) + 1 FROM $table WHERE number LIKE ?)) " +
                        "ON CONFLICT(head) DO UPDATE SET last = last + 1 RETURNING last",
                ).params(year, head.length + 1, "$year%")
                .query(Long::class.java)
                .single()
        return Business.numberOf(head, n)
    }

    private companion object {
        val TABLE = Regex("^[a-z][a-z0-9_]*$")

        /** `-` · 세기 문자 · YY 까지의 길이 (접두어 뒤) */
        const val YEAR_END = 4
    }
}
