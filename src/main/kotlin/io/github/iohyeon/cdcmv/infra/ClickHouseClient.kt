package io.github.iohyeon.cdcmv.infra

import java.math.BigDecimal
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.Properties

/**
 * JDBC 로 ClickHouse 에 문장을 보내는 얇은 래퍼. 호출마다 연결을 새로 연다.
 * 드라이버(clickhouse-jdbc)는 실행하는 쪽의 클래스패스에 있어야 한다.
 */
class ClickHouseClient(private val connect: () -> Connection) {

    fun execute(vararg statements: String) = execute(statements.asList())

    fun execute(statements: List<String>) = connect().use { c ->
        c.createStatement().use { s -> statements.forEach { s.execute(it) } }
    }

    /** 첫 행 첫 열을 문자열로 읽는다. 값이 NULL 이면 빈 문자열 */
    fun scalar(sql: String): String = connect().use { c ->
        c.createStatement().use { s ->
            s.executeQuery(sql).use { rs ->
                check(rs.next()) { "결과 행이 없다: $sql" }
                rs.getString(1) ?: ""
            }
        }
    }

    /** 금액 합계를 소수 둘째 자리로 읽는다. 빈 테이블의 합계(NULL)는 0.00 으로 본다 */
    fun decimal(sql: String): BigDecimal = BigDecimal(scalar(sql).ifEmpty { "0" }).setScale(2)

    fun <T> rows(sql: String, map: (ResultSet) -> T): List<T> = connect().use { c ->
        c.createStatement().use { s ->
            s.executeQuery(sql).use { rs -> generateSequence { if (rs.next()) map(rs) else null }.toList() }
        }
    }

    companion object {
        fun of(jdbcUrl: String, user: String, password: String) = ClickHouseClient {
            DriverManager.getConnection(
                jdbcUrl,
                Properties().apply {
                    setProperty("user", user)
                    setProperty("password", password)
                },
            )
        }
    }
}
