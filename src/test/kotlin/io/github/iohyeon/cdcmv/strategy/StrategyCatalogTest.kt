package io.github.iohyeon.cdcmv.strategy

import io.github.iohyeon.cdcmv.infra.ExperimentSql
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** 방식 정의가 sql/ 파일과 맞는지 데이터베이스 없이 확인한다 */
class StrategyCatalogTest {

    private val sql = ExperimentSql(Path.of("sql"))

    @Test
    fun `방식마다 04_queries 에 같은 이름의 질의가 하나씩 있다`() {
        assertThat(AggregationStrategy.all.map { it.name }).doesNotHaveDuplicates()
        assertThat(sql.queries.queryNames).containsExactlyInAnyOrderElementsOf(AggregationStrategy.all.map { it.name })
    }

    @Test
    fun `읽기 질의는 방식이 밝힌 테이블을 읽는다`() {
        AggregationStrategy.all.forEach { strategy ->
            assertThat(sql.queries.query(strategy.name, mapOf("db" to "x")))
                .`as`(strategy.name)
                .contains("FROM x.${strategy.readsFrom}")
        }
    }

    @Test
    fun `증분 뷰와 갱신형 뷰는 방식이 밝힌 입력 테이블에서 대상 테이블로 쓴다`() {
        val schema = sql.schema.statements(mapOf("db" to "x"))
        AggregationStrategy.all.filter { it.upkeep == Upkeep.INSERT_TRIGGER }.forEach { strategy ->
            assertThat(schema).`as`(strategy.name).anySatisfy {
                assertThat(it).startsWith("CREATE MATERIALIZED VIEW")
                    .contains("TO x.${strategy.readsFrom} ")
                    .contains("FROM x.${strategy.input.table}")
            }
        }
        assertThat(schema).anySatisfy {
            assertThat(it).startsWith("CREATE MATERIALIZED VIEW x.${RefreshableMv.readsFrom}").contains("REFRESH")
        }
    }

    @Test
    fun `bench 스크립트가 읽을 수 있도록 질의는 표시 바로 뒤 SELECT 한 줄이다`() {
        // bench/common.sh 의 query 는 `-- name:` 뒤 첫 SELECT 줄 하나만 읽는다
        val lines = Files.readAllLines(Path.of("sql/04_queries.sql"))
        AggregationStrategy.all.forEach { strategy ->
            val marker = lines.indexOf("-- name: ${strategy.name}")
            val select = lines.drop(marker + 1).first { !it.startsWith("--") }
            assertThat(select).`as`(strategy.name).startsWith("SELECT").endsWith(";")
        }
    }
}
