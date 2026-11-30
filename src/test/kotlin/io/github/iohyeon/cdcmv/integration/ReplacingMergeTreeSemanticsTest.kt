package io.github.iohyeon.cdcmv.integration

import io.github.iohyeon.cdcmv.scenario.Scenarios
import io.github.iohyeon.cdcmv.scenario.ScriptedDeliveries
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.client
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.database
import io.github.iohyeon.cdcmv.support.ClickHouseFixture.replayer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** 방식 1 과 5 가 기대는 ReplacingMergeTree(version, is_deleted) 의 FINAL 동작을 직접 확인한다 */
class ReplacingMergeTreeSemanticsTest {

    private fun ScriptedDeliveries.subjectOrder() = deliveries.first { it != Scenarios.control }.orderId

    @Test
    fun `높은 버전이 먼저 도착해도 FINAL 은 높은 버전을 남긴다`() {
        val db = "rmt_order"
        database.create(db)
        database.stopMerges(db, "orders_cdc")
        replayer.replay(db, Scenarios.outOfOrder)

        val orderId = Scenarios.outOfOrder.subjectOrder()
        assertThat(client.scalar("SELECT status FROM $db.orders_cdc FINAL WHERE order_id = $orderId")).isEqualTo("REFUNDED")
    }

    @Test
    fun `is_deleted 가 1 인 버전이 최신이면 FINAL 결과에서 주문이 빠진다`() {
        val db = "rmt_delete"
        database.create(db)
        database.stopMerges(db, "orders_cdc")
        replayer.replay(db, Scenarios.delete)

        val orderId = Scenarios.delete.subjectOrder()
        // 두 버전이 실제로 들어갔는지 먼저 확인한다. 행이 없어도 FINAL 결과는 0 이 되기 때문이다
        assertThat(client.scalar("SELECT count() FROM $db.orders_cdc WHERE order_id = $orderId")).isEqualTo("2")
        assertThat(client.scalar("SELECT count() FROM $db.orders_cdc FINAL WHERE order_id = $orderId")).isEqualTo("0")
    }

    @Test
    fun `FINAL 질의의 status 조건은 optimize_move_to_prewhere_if_final 을 켜도 FINAL 뒤에 적용되고, 직접 쓴 PREWHERE 만 앞에 적용된다`() {
        val db = "rmt_prewhere"
        database.create(db)
        database.stopMerges(db, "orders_cdc")
        // 대조 주문 PAID 30 과, v2 REFUNDED 50 이 먼저 들어온 뒤 v1 PAID 50 이 들어온 주문
        replayer.replay(db, Scenarios.outOfOrder)

        assertThat(client.scalar("SELECT value FROM system.settings WHERE name = 'optimize_move_to_prewhere_if_final'")).isEqualTo("0")
        val finalWhere = "SELECT sum(amount) FROM $db.orders_cdc FINAL WHERE status = 'PAID'"
        assertThat(client.decimal(finalWhere)).isEqualByComparingTo("30.00")
        // 이 설정을 켜도 25.8 은 FINAL 질의에서 정렬 키(order_id) 조건만 PREWHERE 로 옮긴다
        assertThat(client.decimal("$finalWhere SETTINGS optimize_move_to_prewhere_if_final = 1")).isEqualByComparingTo("30.00")
        // PREWHERE 는 FINAL 처리 전에 적용되므로, v2 REFUNDED 가 걸러진 뒤 남은 v1 PAID 50 이 최신 행처럼 더해진다
        assertThat(client.decimal("SELECT sum(amount) FROM $db.orders_cdc FINAL PREWHERE status = 'PAID'")).isEqualByComparingTo("80.00")
    }
}
