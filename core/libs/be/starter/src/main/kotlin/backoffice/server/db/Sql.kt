package backoffice.server.db

import org.springframework.jdbc.core.simple.JdbcClient

/** 널이 섞일 수 있는 위치 인자 — JdbcClient 의 vararg params 는 널을 받지 않는다 */
fun JdbcClient.StatementSpec.args(vararg values: Any?): JdbcClient.StatementSpec = params(values.toList())
