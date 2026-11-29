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
        replayer.replay(db, Scenarios.outOfOrder)

        val orderId = Scenarios.outOfOrder.subjectOrder()
        assertThat(client.scalar("SELECT status FROM $db.orders_cdc FINAL WHERE order_id = $orderId")).isEqualTo("REFUNDED")
    }

    @Test
    fun `is_deleted 가 1 인 버전이 최신이면 FINAL 결과에서 주문이 빠진다`() {
        val db = "rmt_delete"
        database.create(db)
        replayer.replay(db, Scenarios.delete)

        val orderId = Scenarios.delete.subjectOrder()
        assertThat(client.scalar("SELECT count() FROM $db.orders_cdc FINAL WHERE order_id = $orderId")).isEqualTo("0")
    }
}
