package backoffice.server.db

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * 시각 — 저장은 ISO 8601 UTC 문자열(밀리초까지, 예: `2026-10-27T01:03:21.000Z`). 문자열 비교가 시각 비교와 같다.
 * 시각을 계산하는 SQL 은 DB 마다 문법이 달라 이 한 곳에 모은다 (docs/13. 기술 스택.md §2-7).
 * 만료 시각을 넣을 때와 비교할 때 모두 DB 의 시각을 쓴다 (docs/03. 로그인.md §5-8).
 */
object DbTime {
    /** 지금 (SQL 식) */
    const val NOW = "strftime('%Y-%m-%dT%H:%M:%fZ','now')"

    /** 지금 + [seconds] 초 (SQL 식) */
    fun plusSeconds(seconds: Long) = "strftime('%Y-%m-%dT%H:%M:%fZ','now','${if (seconds >= 0) "+" else ""}$seconds seconds')"

    /** 지금 - [days] 일 (SQL 식) */
    fun minusDays(days: Long) = "strftime('%Y-%m-%dT%H:%M:%fZ','now','-$days days')"

    /** 지금 - [years] 년 (SQL 식) */
    fun minusYears(years: Long) = "strftime('%Y-%m-%dT%H:%M:%fZ','now','-$years years')"

    /** 두 시각의 차이(초, SQL 식) — `a` · `b` 는 칸 이름이나 식 */
    fun secondsBetween(
        a: String,
        b: String,
    ) = "CAST(ROUND((julianday($b) - julianday($a)) * 86400) AS INTEGER)"

    private val format: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun format(i: Instant): String = format.format(i)

    fun parse(s: String): Instant = Instant.parse(s)
}
