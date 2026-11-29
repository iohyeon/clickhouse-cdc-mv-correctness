package io.github.iohyeon.cdcmv.infra

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** 데이터베이스 없이 sql/ 파일 읽기 규칙만 확인한다 */
class SqlScriptTest {

    private val sql = ExperimentSql(Path.of("sql"))

    @Test
    fun `주석 줄을 지우고 자리표시자를 바꾼 뒤 세미콜론으로 문장을 나눈다`() {
        val script = SqlScript(
            """
            -- 설명 {db}
            CREATE DATABASE {db};
              -- 들여쓴 주석
            INSERT INTO {db}.t SELECT {n};
            """.trimIndent()
        )

        assertThat(script.statements(mapOf("db" to "x", "n" to "3")))
            .containsExactly("CREATE DATABASE x", "INSERT INTO x.t SELECT 3")
    }

    @Test
    fun `값을 받지 못한 자리표시자가 남으면 실행 전에 실패한다`() {
        assertThatThrownBy { SqlScript("SELECT {n};").statements(emptyMap()) }
            .hasMessageContaining("{n}")
    }

    @Test
    fun `이름 붙은 질의는 설명 주석을 건너뛰고 SELECT 한 문장을 돌려준다`() {
        assertThat(sql.queries.query("final", mapOf("db" to "x")))
            .isEqualTo("SELECT sum(amount) FROM x.orders_cdc FINAL WHERE status = 'PAID'")
    }

    @Test
    fun `실험 SQL 파일은 테스트가 넘기는 자리표시자만 쓴다`() {
        assertThat(sql.schema.statements(mapOf("db" to "x"))).allMatch { it.startsWith("CREATE") }
        assertThat(sql.generate.statements(mapOf("db" to "x", "n" to "10"))).hasSize(1)
        assertThat(sql.load.statements(mapOf("db" to "x", "v" to "1", "batches" to "1", "b" to "0"))).hasSize(2)
    }
}
