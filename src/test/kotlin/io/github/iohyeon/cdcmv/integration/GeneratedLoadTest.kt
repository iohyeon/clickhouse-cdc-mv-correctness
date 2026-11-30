package io.github.iohyeon.cdcmv.integration

import io.github.iohyeon.cdcmv.domain.CancelRowProducer
import io.github.iohyeon.cdcmv.domain.GroundTruth
import io.github.iohyeon.cdcmv.scenario.Scenarios
import io.github.iohyeon.cdcmv.strategy.AggregationStrategy
import io.github.iohyeon.cdcmv.strategy.LatestStateMv
import io.github.iohyeon.cdcmv.strategy.LatestTupleStateMv
import io.github.iohyeon.cdcmv.strategy.NaiveIncrementalMv
import io.github.iohyeon.cdcmv.strategy.QueryTimeArgMax
import io.github.iohyeon.cdcmv.strategy.QueryTimeFinal
import io.github.iohyeon.cdcmv.strategy.RefreshableMv
import io.github.iohyeon.cdcmv.strategy.SignedCancelRowMv
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.client
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.database
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.replayer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder

/**
 * 주문 1만 건(약 30%가 나중에 버전이 바뀜)을 버전 순서대로 적재한 뒤, 다섯 가지 방식이 읽는 PAID 합계를
 * 들어간 행만으로 계산한 정답과 비교한다.
 * orders_cdc 는 병합을 멈춘 상태로 적재해, FINAL 없이 읽었을 때의 값이 실행마다 같게 한다.
 * orders_signed 도 병합을 멈춰, 들어간 취소 행과 새 행이 상쇄되지 않은 채 남게 한다.
 * 병합을 다시 켜는 마지막 테스트는 테이블 상태를 바꾸므로 순서를 고정해 맨 뒤에 둔다.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class GeneratedLoadTest {

    private val db = "gen"
    private lateinit var truth: GroundTruth

    @BeforeAll
    fun load() {
        database.create(db)
        database.stopMerges(db, "orders_cdc")
        database.stopMerges(db, "orders_signed")
        replayer.replay(db, Scenarios.inOrder)
        database.refresh(db)
        truth = GroundTruth(database.cdcRows(db))
        println("RESULT | 데이터 | 주문 ${truth.orders}, 버전이 바뀐 주문 ${truth.changedOrders}, CDC 행 ${client.scalar("SELECT count() FROM $db.orders_cdc")}")
        println("RESULT | 정답(Kotlin) | ${truth.paidSum} | 대체된 PAID 행 금액 ${truth.supersededPaidSum}")
    }

    private fun sum(strategy: AggregationStrategy) =
        database.paidSum(strategy, db).also { println("RESULT | ${strategy.name} | $it") }

    @Test
    fun `생성 데이터는 주문 1만 건이고 약 30퍼센트가 나중에 바뀐다`() {
        assertThat(truth.orders).isEqualTo(10_000)
        assertThat(truth.changedOrders).isBetween(2_700, 3_300)
        // 정답이 0 이면 합계를 0 끼리 비교하게 되므로 막는다
        assertThat(truth.paidSum).isPositive()
    }

    @Test
    fun `생성 데이터의 행 수와 정답, 대체된 PAID 금액은 결정적인 값이다`() {
        // 02_generate.sql 은 order_id 의 해시로 값을 정하므로 실행마다 같다. 생성 규칙이 바뀌면 이 값도 함께 바꿔야 한다
        assertThat(truth.changedOrders).isEqualTo(2_967)
        assertThat(client.scalar("SELECT count() FROM $db.orders_cdc")).isEqualTo("15986")
        assertThat(truth.paidSum).isEqualByComparingTo("4166466.15")
        assertThat(truth.supersededPaidSum).isEqualByComparingTo("2833065.83")
    }

    @Test
    fun `orders_cdc 에 들어간 행은 원천 이력과 같은 행 묶음이다`() {
        // 행 수만이 아니라 값과 개수까지 같아야 한다(적재 누락, 중복, 값 변형이 없는지)
        assertThat(database.cdcRows(db).groupingBy { it }.eachCount())
            .isEqualTo(database.sourceRows(db).groupingBy { it }.eachCount())
    }

    @Test
    fun `sql 03_load 가 넣은 orders_signed 행은 원천 이력을 CancelRowProducer 에 통과시킨 결과와 같다`() {
        val source = database.sourceRows(db)
        val producer = CancelRowProducer(source)
        val expected = source.flatMap(producer::changesFor)
        val actual = database.signedRows(db)
        println("RESULT | orders_signed 행 | ${actual.size} | 취소 행 ${actual.count { it.sign == -1 }}")

        assertThat(actual).hasSize(expected.size)
        assertThat(actual).hasSize(21_972)
        assertThat(actual.count { it.sign == -1 }).isEqualTo(5_986)
        assertThat(actual.groupingBy { it }.eachCount()).isEqualTo(expected.groupingBy { it }.eachCount())
    }

    @Test
    fun `방식 1 FINAL과 argMax로 읽은 합계는 정답과 같다`() {
        assertThat(sum(QueryTimeFinal)).isEqualByComparingTo(truth.paidSum)
        assertThat(sum(QueryTimeArgMax)).isEqualByComparingTo(truth.paidSum)
    }

    @Test
    fun `방식 2 증분 구체화 뷰의 합계는 정답에 대체된 PAID 행 금액을 더한 값이다`() {
        // 정답 + 대체된 PAID 금액은 정의상 들어간 PAID 행 전체의 금액 합이다.
        // 이 단언은 뷰가 모든 INSERT 블록을 정확히 한 번씩 보고, 더한 값을 한 번도 되돌리지 않았다는 것을 확인한다.
        val naive = sum(NaiveIncrementalMv)
        assertThat(truth.supersededPaidSum).isPositive()
        assertThat(naive).isNotEqualByComparingTo(truth.paidSum)
        assertThat(naive).isEqualByComparingTo(truth.paidSum + truth.supersededPaidSum)
    }

    @Test
    fun `방식 3 취소 행을 함께 보내면 증분 구체화 뷰의 합계가 정답과 같다`() {
        assertThat(sum(SignedCancelRowMv)).isEqualByComparingTo(truth.paidSum)
    }

    @Test
    fun `방식 4 주문별 argMax 상태를 쌓으면 두 번째 집계 뒤 정답과 같다`() {
        assertThat(sum(LatestStateMv)).isEqualByComparingTo(truth.paidSum)
        assertThat(sum(LatestTupleStateMv)).isEqualByComparingTo(truth.paidSum)
        // 상태 테이블은 주문 하나에 한 행으로 줄지 않은 채 쌓여 있을 수 있다(병합 전). 행 수는 기록만 한다.
        println("RESULT | order_latest 행 수 | ${client.scalar("SELECT count() FROM $db.order_latest")}")
        println("RESULT | order_latest_tuple 행 수 | ${client.scalar("SELECT count() FROM $db.order_latest_tuple")}")
    }

    @Test
    fun `방식 5 갱신형 구체화 뷰는 갱신 직후 정답과 같다`() {
        assertThat(sum(RefreshableMv)).isEqualByComparingTo(truth.paidSum)
    }

    @Test
    @Order(Int.MAX_VALUE)
    fun `FINAL 없이 읽으면 병합 전에는 틀리고, 병합 뒤에는 맞지만 증분 뷰의 합계는 병합과 무관하게 틀린 채 남는다`() {
        // 병합 뒤 FINAL 없이 읽은 값이 맞는 것은 이 데이터에 삭제 행이 없고 파티션이 하나라 OPTIMIZE FINAL 이 주문마다 한 행만 남기기 때문이다.
        // 삭제가 최신인 주문은 CLEANUP 없이 병합하면 is_deleted = 1 행이 남는다.
        val noFinal = "SELECT sum(amount) FROM $db.orders_cdc WHERE status = 'PAID'"
        val before = client.decimal(noFinal).also { println("RESULT | FINAL 없이, 병합 전 | $it") }
        assertThat(before).isEqualByComparingTo(truth.paidSum + truth.supersededPaidSum)

        client.execute(
            "SYSTEM START MERGES $db.orders_cdc",
            "OPTIMIZE TABLE $db.orders_cdc FINAL",
            "OPTIMIZE TABLE $db.paid_daily_naive FINAL",
        )
        val after = client.decimal(noFinal).also { println("RESULT | FINAL 없이, OPTIMIZE FINAL 뒤 | $it") }
        assertThat(after).isEqualByComparingTo(truth.paidSum)
        assertThat(sum(NaiveIncrementalMv)).isEqualByComparingTo(truth.paidSum + truth.supersededPaidSum)
        assertThat(sum(QueryTimeFinal)).isEqualByComparingTo(truth.paidSum)
    }
}
