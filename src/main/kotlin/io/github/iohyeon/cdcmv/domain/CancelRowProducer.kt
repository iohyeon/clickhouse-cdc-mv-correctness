package io.github.iohyeon.cdcmv.domain

/** VersionedCollapsingMergeTree 에 들어가는 행. sign 이 +1 이면 새 상태, -1 이면 이전 상태의 취소다 */
data class SignedChange(val row: OrderVersion, val sign: Int) {
    init {
        require(sign == 1 || sign == -1) { "sign 은 +1 또는 -1: $sign" }
    }
}

/**
 * 방식 3(취소 행 방식)의 생산자 모델. 원천 쪽 이력을 알고 있어서, 주문의 새 버전을 보낼 때
 * 직전 버전의 취소 행(-1)과 새 행(+1)을 한 묶음으로 보낸다. 삭제 버전은 새 행 없이 직전 버전의 취소 행만 보낸다.
 *
 * 직전 버전은 도착한 행이 아니라 원천 이력에서 찾는다. 그래서 높은 버전이 먼저 도착해도 취소 행은 함께 나간다.
 * 직전 버전이 삭제 행이어도 취소 행을 보내며, 이 금액은 더한 적이 없으므로 뷰(mv_paid_daily_signed)가 is_deleted = 0 으로 거른다.
 *
 * sql/03_load.sql 의 orders_signed 적재와 같은 규칙이다. 다만 SQL 은 직전 버전을 version - 1 로 찾으므로 버전이 빈틈없이
 * 늘어나는 데이터에서만 같다. 생성 데이터에서 두 결과가 같은 행 묶음인지는 GeneratedLoadTest 가 확인한다.
 */
class CancelRowProducer(history: Collection<OrderVersion>) {

    private val byOrder: Map<Long, List<OrderVersion>> = history.distinct().groupBy { it.orderId }

    /** 행 하나를 전달할 때 orders_signed 에 한 번의 INSERT 로 들어가는 묶음 */
    fun changesFor(delivered: OrderVersion): List<SignedChange> {
        val previous = byOrder[delivered.orderId].orEmpty()
            .filter { it.version < delivered.version }
            .maxByOrNull { it.version }
        return listOfNotNull(
            previous?.let { SignedChange(it, -1) },
            delivered.takeUnless { it.deleted }?.let { SignedChange(it, 1) },
        )
    }
}
