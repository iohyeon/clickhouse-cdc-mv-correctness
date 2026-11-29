package io.github.iohyeon.cdcmv.domain

import io.github.iohyeon.cdcmv.domain.OrderStatus.PAID
import io.github.iohyeon.cdcmv.domain.OrderStatus.REFUNDED
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** 데이터베이스 없이 정답 계산 규칙만 확인한다 */
class GroundTruthTest {

    private fun row(id: Long, v: Long, status: OrderStatus, amount: String, deleted: Boolean = false) =
        OrderVersion(id, v, status, amount.toBigDecimal(), deleted)

    @Test
    fun `주문마다 가장 높은 버전만 정답에 들어가고 이전 PAID 버전은 대체된 금액으로 남는다`() {
        val truth = GroundTruth(listOf(row(1, 1, PAID, "100.00"), row(1, 2, PAID, "70.00"), row(2, 1, PAID, "30.00")))

        assertThat(truth.paidSum).isEqualByComparingTo("100.00")          // 70 + 30
        assertThat(truth.supersededPaidSum).isEqualByComparingTo("100.00") // 주문 1 의 v1
        assertThat(truth.orders).isEqualTo(2)
        assertThat(truth.changedOrders).isEqualTo(1)
    }

    @Test
    fun `최신 버전이 REFUNDED 면 주문이 합계에서 빠진다`() {
        val truth = GroundTruth(listOf(row(1, 1, PAID, "50.00"), row(1, 2, REFUNDED, "50.00")))

        assertThat(truth.paidSum).isEqualByComparingTo("0.00")
        assertThat(truth.supersededPaidSum).isEqualByComparingTo("50.00")
    }

    @Test
    fun `삭제 표시가 붙은 최신 버전은 PAID 여도 합계에서 빠진다`() {
        val truth = GroundTruth(listOf(row(1, 1, PAID, "80.00"), row(1, 2, PAID, "80.00", deleted = true)))

        assertThat(truth.paidSum).isEqualByComparingTo("0.00")
        assertThat(truth.supersededPaidSum).isEqualByComparingTo("80.00") // 삭제 버전 자체는 세지 않는다
    }

    @Test
    fun `도착 순서가 바뀌어도 정답은 같다`() {
        val rows = listOf(row(1, 1, PAID, "50.00"), row(1, 2, REFUNDED, "50.00"), row(2, 1, PAID, "30.00"))
        val inOrder = GroundTruth(rows)
        val reversed = GroundTruth(rows.reversed())

        assertThat(reversed.paidSum).isEqualByComparingTo(inOrder.paidSum)
        assertThat(reversed.supersededPaidSum).isEqualByComparingTo(inOrder.supersededPaidSum)
    }

    @Test
    fun `같은 버전이 같은 값으로 두 번 들어오면 한 행을 최신으로 보고 사본은 대체된 금액에 넣는다`() {
        val v2 = row(1, 2, PAID, "70.00")
        val truth = GroundTruth(listOf(row(1, 1, PAID, "100.00"), v2, v2))

        assertThat(truth.paidSum).isEqualByComparingTo("70.00")
        assertThat(truth.supersededPaidSum).isEqualByComparingTo("170.00") // v1 100 + v2 사본 70
    }

    @Test
    fun `같은 버전에 다른 값이 들어오면 최신 행을 정할 수 없어 실패한다`() {
        val rows = listOf(row(1, 2, PAID, "70.00"), row(1, 2, REFUNDED, "70.00"))

        assertThatThrownBy { GroundTruth(rows) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("같은 version 에 다른 값")
    }

    @Test
    fun `금액의 소수 자리가 둘이 아니면 행을 만들 수 없다`() {
        assertThatThrownBy { OrderVersion(1, 1, PAID, "70.0".toBigDecimal()) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
