package io.github.iohyeon.cdcmv.domain

import java.math.BigDecimal

enum class OrderStatus { PAID, REFUNDED }

/**
 * CDC 가 주문 변경 한 건을 옮겨 온 행. 같은 주문에서는 version 이 큰 행이 최신이다.
 * 삭제도 행을 지우지 않고 deleted = true 인 새 버전으로 들어온다.
 *
 * 금액은 소수 둘째 자리로 고정한다. 같은 버전이 두 번 전달됐는지 값으로 비교할 때 BigDecimal 의 scale 이 달라 다른 행으로 보이지 않게 하기 위해서다.
 */
data class OrderVersion(
    val orderId: Long,
    val version: Long,
    val status: OrderStatus,
    val amount: BigDecimal,
    val deleted: Boolean = false,
) {
    init {
        require(amount.scale() == 2) { "금액은 소수 둘째 자리까지 쓴다: $amount" }
    }

    /** 결제 완료 금액 합계에 들어가는 행인가: PAID 이고 삭제 표시가 없다 */
    val countsAsPaid: Boolean get() = status == OrderStatus.PAID && !deleted
}
