package io.github.iohyeon.cdcmv.strategy

/** 방식 1. 읽을 때 FINAL 로 주문마다 최신 버전만 남긴 뒤 더한다 */
data object QueryTimeFinal : AggregationStrategy {
    override val name = "final"
    override val input = CdcTable.VERSIONED
    override val readsFrom = "orders_cdc"
    override val upkeep = Upkeep.READ_TIME
}

/** 방식 1 의 다른 형태. FINAL 없이 주문별 argMax(..., version) 로 최신 값을 고른 뒤 더한다 */
data object QueryTimeArgMax : AggregationStrategy {
    override val name = "argmax"
    override val input = CdcTable.VERSIONED
    override val readsFrom = "orders_cdc"
    override val upkeep = Upkeep.READ_TIME
}

/** 방식 2. 증분 구체화 뷰가 INSERT 블록의 PAID 금액을 날짜별 합계에 더한다. 이전 버전 행을 빼지 못한다 */
data object NaiveIncrementalMv : AggregationStrategy {
    override val name = "naive"
    override val input = CdcTable.VERSIONED
    override val readsFrom = "paid_daily_naive"
    override val upkeep = Upkeep.INSERT_TRIGGER
}

/** 방식 3. 생산자가 보낸 취소 행(-1)과 새 행(+1)을 증분 구체화 뷰가 sum(amount * sign) 으로 더한다 */
data object SignedCancelRowMv : AggregationStrategy {
    override val name = "signed"
    override val input = CdcTable.SIGNED
    override val readsFrom = "paid_daily_signed"
    override val upkeep = Upkeep.INSERT_TRIGGER
}

/** 방식 4. 증분 구체화 뷰가 주문별로 컬럼마다 argMaxState 를 쌓고, 읽을 때 argMaxMerge 뒤 한 번 더 집계한다 */
data object LatestStateMv : AggregationStrategy {
    override val name = "latest"
    override val input = CdcTable.VERSIONED
    override val readsFrom = "order_latest"
    override val upkeep = Upkeep.INSERT_TRIGGER
}

/** 방식 4 의 다른 형태. (amount, status, is_deleted) 튜플 하나에 argMaxState 를 쌓는다 */
data object LatestTupleStateMv : AggregationStrategy {
    override val name = "latest_tuple"
    override val input = CdcTable.VERSIONED
    override val readsFrom = "order_latest_tuple"
    override val upkeep = Upkeep.INSERT_TRIGGER
}

/** 방식 5. 갱신형 구체화 뷰가 갱신할 때마다 orders_cdc FINAL 의 날짜별 합계를 다시 계산해 결과 전체를 바꾼다 */
data object RefreshableMv : AggregationStrategy {
    override val name = "refreshable"
    override val input = CdcTable.VERSIONED
    override val readsFrom = "rmv_paid_daily"
    override val upkeep = Upkeep.REFRESH
}
