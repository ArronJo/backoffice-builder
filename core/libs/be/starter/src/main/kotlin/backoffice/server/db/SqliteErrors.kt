package backoffice.server.db

import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.support.SQLExceptionSubclassTranslator
import org.springframework.jdbc.support.SQLExceptionTranslator
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.sql.SQLException

/**
 * SQLite 의 제약 위반을 Spring 의 [DataIntegrityViolationException] 으로 바꾼다. SQLite 드라이버는 SQLState 를 주지 않아
 * Spring 이 스스로 알아보지 못하고, 중복을 잡는 `catch` 가 모두 지나쳐 500 이 된다. 나머지 오류는 Spring 의 기본 변환에 맡긴다
 */
class SqliteErrors : SQLExceptionTranslator {
    private val fallback = SQLExceptionSubclassTranslator()

    override fun translate(
        task: String,
        sql: String?,
        ex: SQLException,
    ): DataAccessException? {
        val code = (ex as? SQLiteException)?.resultCode ?: return fallback.translate(task, sql, ex)
        return when {
            code == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE || code == SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY -> DuplicateKeyException("$task — 중복", ex)
            code.name.startsWith("SQLITE_CONSTRAINT") -> DataIntegrityViolationException("$task — 제약 위반", ex)
            else -> fallback.translate(task, sql, ex)
        }
    }
}
