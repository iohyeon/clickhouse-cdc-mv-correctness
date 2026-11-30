package io.github.iohyeon.cdcmv.integration

import io.github.iohyeon.cdcmv.domain.GroundTruth
import io.github.iohyeon.cdcmv.scenario.GeneratedInOrder
import io.github.iohyeon.cdcmv.strategy.NaiveIncrementalMv
import io.github.iohyeon.cdcmv.strategy.QueryTimeFinal
import io.github.iohyeon.cdcmv.strategy.RefreshableMv
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.client
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.database
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.replayer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * 갱신형 구체화 뷰는 갱신한 시점의 정답을 보여 주고, 그 뒤에 들어온 변경은 다음 갱신 전까지 반영하지 않는다.
 * 이 버전(25.8)에서 갱신형 뷰를 만들 때 실험 기능 설정이 필요 없는지도 확인한다.
 */
class RefreshableTest {

    @Test
    fun `갱신형 구체화 뷰는 실험 기능 설정 없이 만들어진다`() {
        // allow_experimental_refreshable_materialized_view 는 이 버전에서 아무 일도 하지 않는 설정으로 남아 있다
        assertThat(client.scalar("SELECT is_obsolete FROM system.settings WHERE name = 'allow_experimental_refreshable_materialized_view'"))
            .isEqualTo("1")
        database.create("rmv_ga")
        assertThat(client.scalar("SELECT count() FROM system.view_refreshes WHERE database = 'rmv_ga'")).isEqualTo("1")
    }

    @Test
    fun `갱신 뒤 들어온 환불은 다음 갱신 전까지 갱신형 뷰에 반영되지 않는다`() {
        val db = "stale"
        database.create(db)
        // 정답을 FINAL 없이 읽은 행으로 계산하므로 병합이 끼어들지 않게 한다
        database.stopMerges(db, "orders_cdc")
        replayer.replay(db, GeneratedInOrder(key = db, label = "갱신 지연", orders = 1_000, batches = 1))

        // EMPTY 로 만들었으므로 첫 갱신 전에는 비어 있다
        assertThat(client.scalar("SELECT count() FROM $db.${RefreshableMv.readsFrom}")).isEqualTo("0")

        database.refresh(db)
        val before = GroundTruth(database.cdcRows(db)).paidSum
        assertThat(before).isEqualByComparingTo("402869.13")
        assertThat(database.paidSum(RefreshableMv, db)).isEqualByComparingTo(before)
        val naiveBefore = database.paidSum(NaiveIncrementalMv, db)

        // 현재 PAID 인 주문 하나에 REFUNDED 새 버전을 넣는다(금액은 그대로 두고 상태만 바꾼다)
        val (orderId, amount) = client.scalar(
            "SELECT concat(toString(order_id), ',', toString(amount)) FROM $db.orders_cdc FINAL WHERE status = 'PAID' ORDER BY order_id LIMIT 1"
        ).split(",")
        client.execute(
            """
            INSERT INTO $db.orders_cdc
            SELECT order_id, version + 1, 'REFUNDED', amount, order_date, now(), 0
            FROM $db.orders_cdc FINAL WHERE order_id = $orderId
            """.trimIndent()
        )
        val after = GroundTruth(database.cdcRows(db)).paidSum
        assertThat(after).isEqualByComparingTo(before - amount.toBigDecimal())
        assertThat(after).isEqualByComparingTo("402049.26")

        val stale = database.paidSum(RefreshableMv, db)
        println("RESULT | 갱신형 뷰 | 갱신 직후 $before | 환불 뒤 정답 $after | 갱신 전 뷰 값 $stale")
        assertThat(database.paidSum(QueryTimeFinal, db)).isEqualByComparingTo(after)
        assertThat(stale).isEqualByComparingTo(before)
        // 증분 뷰는 REFUNDED 행을 더하지 않을 뿐 예전 PAID 행을 빼지 못하므로 값이 그대로다
        assertThat(database.paidSum(NaiveIncrementalMv, db)).isEqualByComparingTo(naiveBefore)
        // 다음 자동 갱신은 아직 예정 상태다
        assertThat(client.scalar("SELECT status FROM system.view_refreshes WHERE database = '$db'")).isEqualTo("Scheduled")

        database.refresh(db)
        assertThat(database.paidSum(RefreshableMv, db)).isEqualByComparingTo(after)
    }
}
