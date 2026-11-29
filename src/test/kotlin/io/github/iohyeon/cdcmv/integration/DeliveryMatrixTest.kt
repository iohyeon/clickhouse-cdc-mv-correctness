package io.github.iohyeon.cdcmv.integration

import io.github.iohyeon.cdcmv.domain.GroundTruth
import io.github.iohyeon.cdcmv.domain.OrderVersion
import io.github.iohyeon.cdcmv.integration.DeliveryMatrixTest.Verdict.CORRECT
import io.github.iohyeon.cdcmv.integration.DeliveryMatrixTest.Verdict.WRONG
import io.github.iohyeon.cdcmv.scenario.DeliveryScenario
import io.github.iohyeon.cdcmv.scenario.GeneratedInOrder
import io.github.iohyeon.cdcmv.scenario.Scenarios
import io.github.iohyeon.cdcmv.scenario.ScriptedDeliveries
import io.github.iohyeon.cdcmv.strategy.AggregationStrategy
import io.github.iohyeon.cdcmv.strategy.NaiveIncrementalMv
import io.github.iohyeon.cdcmv.strategy.SignedCancelRowMv
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.database
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.replayer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicContainer
import org.junit.jupiter.api.DynamicContainer.dynamicContainer
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

/**
 * 전달 시나리오 네 가지와 집계 방식 다섯 가지(방식 1 과 4 는 질의 두 개씩, 모두 일곱 개)의 조합마다 합계가 정답과 같은지 단언한다.
 * 기대 결과는 아래 [expected] 표 한 곳에 적고, 시나리오마다 데이터베이스를 하나 만들어 모든 방식을 함께 읽는다.
 * 정답은 그 데이터베이스의 orders_cdc 에 들어간 행만으로 계산한다. 그 행이 병합으로 줄지 않도록 orders_cdc 의 병합은 멈춘다.
 * 합계 일곱 개는 병합 여부와 무관한 값이므로 병합을 멈춰도 판정은 바뀌지 않는다.
 */
class DeliveryMatrixTest {

    enum class Verdict(val label: String) { CORRECT("맞음"), WRONG("틀림") }

    /** 표의 열 순서. 결과 출력(RESULT 줄)도 이 순서를 따른다 */
    private val columns = AggregationStrategy.all

    private val expected: Map<DeliveryScenario, List<Verdict>> = mapOf(
        //                       final    argmax   naive  signed   latest   latest_tuple refreshable
        Scenarios.inOrder to listOf(CORRECT, CORRECT, WRONG, CORRECT, CORRECT, CORRECT, CORRECT),
        Scenarios.duplicate to listOf(CORRECT, CORRECT, WRONG, WRONG, CORRECT, CORRECT, CORRECT),
        Scenarios.outOfOrder to listOf(CORRECT, CORRECT, WRONG, CORRECT, CORRECT, CORRECT, CORRECT),
        Scenarios.delete to listOf(CORRECT, CORRECT, WRONG, CORRECT, CORRECT, CORRECT, CORRECT),
    )

    /** 손으로 정한 시나리오의 정답(손 계산) */
    private val expectedTruth: Map<ScriptedDeliveries, String> = mapOf(
        Scenarios.duplicate to "100.00",  // 30 + 70
        Scenarios.outOfOrder to "30.00",  // 주문 2 는 최신 버전이 REFUNDED
        Scenarios.delete to "30.00",      // 주문 3 은 최신 버전이 삭제
    )

    /** 손으로 정한 시나리오에서 틀리는 칸의 값(손 계산) */
    private val wrongValues: Map<Pair<ScriptedDeliveries, AggregationStrategy>, String> = mapOf(
        (Scenarios.duplicate to NaiveIncrementalMv) to "270.00",  // 30 + 100 + 70 + 70
        (Scenarios.duplicate to SignedCancelRowMv) to "70.00",    // 30 + 100 - 100 + 70 - 100 + 70
        (Scenarios.outOfOrder to NaiveIncrementalMv) to "80.00",  // 뒤늦게 온 v1 PAID 50 이 더해진다
        (Scenarios.delete to NaiveIncrementalMv) to "110.00",     // v1 의 80 이 남는다(뷰는 is_deleted = 1 행만 거른다)
    )

    private class Outcome(
        val rows: List<OrderVersion>,
        val sourceRows: List<OrderVersion>,
        val truth: GroundTruth,
        val sums: Map<AggregationStrategy, BigDecimal>,
    )

    @Test
    fun `기대 표는 모든 시나리오와 방식을 빠짐없이 덮고 틀리는 칸마다 손 계산 값이 있다`() {
        assertThat(expected.keys).containsExactlyElementsOf(Scenarios.all)
        assertThat(expected.values).allSatisfy { assertThat(it).hasSize(columns.size) }
        val scriptedWrongCells = expected.filterKeys { it is ScriptedDeliveries }.flatMap { (scenario, verdicts) ->
            columns.zip(verdicts).filter { it.second == WRONG }.map { scenario to it.first }
        }
        assertThat(wrongValues.keys.toList<Pair<DeliveryScenario, AggregationStrategy>>())
            .containsExactlyInAnyOrderElementsOf(scriptedWrongCells)
    }

    @TestFactory
    fun `전달 시나리오와 집계 방식의 조합마다 정답 여부가 표와 같다`(): List<DynamicContainer> =
        expected.map { (scenario, verdicts) ->
            val outcome = lazy { replay(scenario) }
            val checks = mutableListOf<DynamicNode>()
            when (scenario) {
                is ScriptedDeliveries -> {
                    checks += dynamicTest("CDC 테이블에 전달한 행이 빠짐없이 들어갔다") {
                        assertThat(outcome.value.rows).containsExactlyInAnyOrderElementsOf(scenario.deliveries)
                    }
                    checks += dynamicTest("정답은 손 계산 값 ${expectedTruth.getValue(scenario)} 과 같다") {
                        assertThat(outcome.value.truth.paidSum).isEqualByComparingTo(expectedTruth.getValue(scenario))
                    }
                }
                is GeneratedInOrder -> {
                    checks += dynamicTest("CDC 테이블에 원천 이력과 같은 행 묶음이 들어갔다") {
                        assertThat(outcome.value.rows.groupingBy { it }.eachCount())
                            .isEqualTo(outcome.value.sourceRows.groupingBy { it }.eachCount())
                    }
                    checks += dynamicTest("정답은 0 보다 크다") {
                        assertThat(outcome.value.truth.paidSum).isPositive()
                    }
                }
            }
            columns.zip(verdicts).forEach { (strategy, verdict) ->
                checks += dynamicTest("${strategy.name}: ${verdict.label}") { assertCell(scenario, strategy, verdict, outcome.value) }
            }
            // 정답 + 대체된 PAID 금액은 정의상 들어간 PAID 행 전체의 합이다. 뷰가 모든 블록을 한 번씩 보고 되돌리지 않았는지 확인한다
            checks += dynamicTest("naive 합계는 정답에 대체된 PAID 행 금액을 더한 값이다") {
                val o = outcome.value
                assertThat(o.sums.getValue(NaiveIncrementalMv)).isEqualByComparingTo(o.truth.paidSum + o.truth.supersededPaidSum)
            }
            dynamicContainer(scenario.label, checks)
        }

    private fun assertCell(scenario: DeliveryScenario, strategy: AggregationStrategy, verdict: Verdict, o: Outcome) {
        val actual = o.sums.getValue(strategy)
        when (verdict) {
            CORRECT -> assertThat(actual).`as`(strategy.name).isEqualByComparingTo(o.truth.paidSum)
            WRONG -> {
                assertThat(actual).`as`(strategy.name).isNotEqualByComparingTo(o.truth.paidSum)
                wrongValues[scenario to strategy]?.let { assertThat(actual).`as`(strategy.name).isEqualByComparingTo(it) }
            }
        }
    }

    private fun replay(scenario: DeliveryScenario): Outcome {
        val db = "matrix_${scenario.key}"
        database.create(db)
        // 병합이 돌면 orders_cdc 의 이전 버전 행이 합쳐져 사라진다. 정답 계산에 들어간 행 그대로를 쓰려고 멈춘다
        database.stopMerges(db, "orders_cdc")
        replayer.replay(db, scenario)
        database.refresh(db)
        val rows = database.cdcRows(db)
        val sourceRows = if (scenario is GeneratedInOrder) database.sourceRows(db) else emptyList()
        val truth = GroundTruth(rows)
        val sums = columns.associateWith { database.paidSum(it, db) }
        println("RESULT | ${scenario.label} | 정답 ${truth.paidSum} | " + sums.entries.joinToString(" | ") { "${it.key.name} ${it.value}" })
        return Outcome(rows, sourceRows, truth, sums)
    }
}
