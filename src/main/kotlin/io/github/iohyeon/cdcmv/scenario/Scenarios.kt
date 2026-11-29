package io.github.iohyeon.cdcmv.scenario

import io.github.iohyeon.cdcmv.domain.OrderStatus.PAID
import io.github.iohyeon.cdcmv.domain.OrderStatus.REFUNDED
import io.github.iohyeon.cdcmv.domain.OrderVersion

/**
 * 비교에 쓰는 전달 시나리오 네 가지.
 * 손으로 정한 시나리오에는 모두 바뀌지 않는 대조 주문 [control] 을 넣어, 합계가 0 끼리만 비교되지 않게 한다.
 */
object Scenarios {

    /** 대조 주문. 버전이 하나뿐이고 PAID 30.00 이다 */
    val control = OrderVersion(9, 1, PAID, "30.00".toBigDecimal())

    /** 주문 1만 건, 약 30%가 나중에 바뀐다. 버전 하나를 INSERT 3번으로 나눠 넣는다 */
    val inOrder = GeneratedInOrder(key = "in_order", label = "정상 순서", orders = 10_000, batches = 3)

    /** 부분 취소로 금액이 줄어든 v2 가 두 번 전달된다 */
    val duplicate: ScriptedDeliveries = run {
        val v1 = OrderVersion(1, 1, PAID, "100.00".toBigDecimal())
        val v2 = OrderVersion(1, 2, PAID, "70.00".toBigDecimal())
        ScriptedDeliveries("duplicate", "중복 전달", listOf(control, v1, v2, v2))
    }

    /** 환불된 v2 가 v1 보다 먼저 도착한다 */
    val outOfOrder: ScriptedDeliveries = run {
        val v1 = OrderVersion(2, 1, PAID, "50.00".toBigDecimal())
        val v2 = OrderVersion(2, 2, REFUNDED, "50.00".toBigDecimal())
        ScriptedDeliveries("out_of_order", "순서 뒤바뀜", listOf(control, v2, v1))
    }

    /** 삭제가 is_deleted = 1 인 새 버전으로 들어온다 */
    val delete: ScriptedDeliveries = run {
        val v1 = OrderVersion(3, 1, PAID, "80.00".toBigDecimal())
        val v2 = OrderVersion(3, 2, PAID, "80.00".toBigDecimal(), deleted = true)
        ScriptedDeliveries("delete", "삭제", listOf(control, v1, v2))
    }

    val all: List<DeliveryScenario> = listOf(inOrder, duplicate, outOfOrder, delete)
}
