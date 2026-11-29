package io.github.iohyeon.cdcmv.infra

import io.github.iohyeon.cdcmv.domain.OrderVersion
import io.github.iohyeon.cdcmv.domain.SignedChange
import io.github.iohyeon.cdcmv.scenario.DeliveryScenario
import io.github.iohyeon.cdcmv.scenario.GeneratedInOrder
import io.github.iohyeon.cdcmv.scenario.ScriptedDeliveries

/**
 * 시나리오의 CDC 전달을 재현한다. 두 CDC 테이블에 같은 변경을 넣는다.
 * orders_cdc 에는 새 버전 행만(방식 1, 2, 4, 5 의 입력), orders_signed 에는 취소 행과 새 행을(방식 3 의 입력) 넣는다.
 * 모든 INSERT 는 테이블에 걸린 증분 구체화 뷰를 그 블록에 대해 한 번씩 실행시킨다.
 */
class CdcReplayer(private val client: ClickHouseClient, private val sql: ExperimentSql) {

    fun replay(db: String, scenario: DeliveryScenario) = when (scenario) {
        is GeneratedInOrder -> {
            generateSource(db, scenario.orders)
            replaySourceInVersionOrder(db, scenario.batches)
        }
        is ScriptedDeliveries -> deliver(db, scenario)
    }

    /** sql/02_generate.sql 로 source_orders 에 주문 [orders] 건의 버전 이력을 만든다 */
    private fun generateSource(db: String, orders: Int) =
        client.execute(sql.generate.statements(mapOf("db" to db, "n" to "$orders")))

    /** source_orders 의 행을 version 순서대로, 버전마다 [batches] 번의 INSERT 로 나눠 넣는다(sql/03_load.sql). bench/up.sh 와 같은 순서다 */
    private fun replaySourceInVersionOrder(db: String, batches: Int) {
        val maxVersion = client.scalar("SELECT max(version) FROM $db.source_orders").toInt()
        for (v in 1..maxVersion) for (b in 0 until batches) {
            client.execute(sql.load.statements(mapOf("db" to db, "v" to "$v", "batches" to "$batches", "b" to "$b")))
        }
    }

    /** 손으로 정한 전달 순서대로 넣는다. 전달 하나가 INSERT 한 번이다 */
    private fun deliver(db: String, scenario: ScriptedDeliveries) {
        scenario.deliveries.forEach { client.execute("INSERT INTO $db.orders_cdc VALUES ${tuple(columns(it))}") }
        scenario.signedBatches().filter { it.isNotEmpty() }.forEach { batch ->
            client.execute("INSERT INTO $db.orders_signed VALUES " + batch.joinToString(", ") { tuple(columns(it.row) + "${it.sign}") })
        }
    }

    /** orders_cdc 의 컬럼 순서(order_id, version, status, amount, order_date, updated_at, is_deleted)대로 값을 적는다 */
    private fun columns(r: OrderVersion): List<String> = listOf(
        "${r.orderId}",
        "${r.version}",
        "'${r.status}'",
        r.amount.toPlainString(),
        "'$SCRIPTED_ORDER_DATE'",
        "'$SCRIPTED_UPDATED_AT'",
        if (r.deleted) "1" else "0",
    )

    private fun tuple(values: List<String>) = values.joinToString(", ", "(", ")")

    private companion object {
        /** 손으로 정한 시나리오의 주문 날짜. 합계는 날짜 전체를 더하므로 결과에 영향이 없다 */
        const val SCRIPTED_ORDER_DATE = "2026-11-01"

        /** 손으로 정한 시나리오의 updated_at. 어느 방식도 읽지 않으며, 실행마다 같은 행이 들어가도록 고정한다 */
        const val SCRIPTED_UPDATED_AT = "2026-11-01 00:00:00"
    }
}
