package io.github.iohyeon.cdcmv.infra

import io.github.iohyeon.cdcmv.domain.OrderStatus
import io.github.iohyeon.cdcmv.domain.OrderVersion
import io.github.iohyeon.cdcmv.domain.SignedChange
import io.github.iohyeon.cdcmv.strategy.AggregationStrategy
import java.math.BigDecimal
import java.sql.ResultSet

/**
 * 실험용 데이터베이스 하나를 다룬다. 시나리오마다 데이터베이스를 따로 만들어 sql/01_schema.sql 을 그대로 실행하고,
 * 방식별 합계는 sql/04_queries.sql 의 질의로 읽는다.
 */
class ExperimentDatabase(private val client: ClickHouseClient, private val sql: ExperimentSql) {

    /** 데이터베이스를 새로 만들고 실험 테이블과 뷰를 모두 건다 */
    fun create(db: String) {
        client.execute("DROP DATABASE IF EXISTS $db SYNC")
        client.execute(sql.schema.statements(mapOf("db" to db)))
    }

    /** 방식 하나로 PAID 금액 합계를 읽는다. 갱신이 필요한 방식도 갱신하지 않고 지금 값을 읽는다 */
    fun paidSum(strategy: AggregationStrategy, db: String): BigDecimal =
        client.decimal(sql.queries.query(strategy.name, mapOf("db" to db)))

    /** 갱신 단계가 있는 방식(갱신형 구체화 뷰)을 지금 갱신하고 끝날 때까지 기다린다 */
    fun refresh(db: String) = AggregationStrategy.all.filter { it.needsRefresh }.forEach {
        client.execute("SYSTEM REFRESH VIEW $db.${it.readsFrom}", "SYSTEM WAIT VIEW $db.${it.readsFrom}")
    }

    /** CDC 테이블에 들어간 행을 FINAL 없이 그대로 읽는다. 정답 계산의 입력이다 */
    fun cdcRows(db: String): List<OrderVersion> =
        client.rows("SELECT $ROW_COLUMNS FROM $db.orders_cdc", ::orderVersion)

    /** 생성 데이터의 원천 이력(source_orders)을 읽는다 */
    fun sourceRows(db: String): List<OrderVersion> =
        client.rows("SELECT $ROW_COLUMNS FROM $db.source_orders", ::orderVersion)

    /** 방식 3 의 입력 테이블(orders_signed)에 들어간 행을 FINAL 없이 읽는다. 병합을 멈춰야 취소 행이 상쇄되지 않은 채 보인다 */
    fun signedRows(db: String): List<SignedChange> =
        client.rows("SELECT $ROW_COLUMNS, sign FROM $db.orders_signed") { rs -> SignedChange(orderVersion(rs), rs.getInt(6)) }

    fun stopMerges(db: String, table: String) = client.execute("SYSTEM STOP MERGES $db.$table")

    private fun orderVersion(rs: ResultSet) = OrderVersion(
        orderId = rs.getLong(1),
        version = rs.getLong(2),
        status = OrderStatus.valueOf(rs.getString(3)),
        amount = rs.getBigDecimal(4).setScale(2),
        deleted = rs.getInt(5) == 1,
    )

    private companion object {
        const val ROW_COLUMNS = "order_id, version, status, amount, is_deleted"
    }
}
