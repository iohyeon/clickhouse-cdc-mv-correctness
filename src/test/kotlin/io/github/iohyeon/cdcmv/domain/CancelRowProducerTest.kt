package io.github.iohyeon.cdcmv.domain

import io.github.iohyeon.cdcmv.domain.OrderStatus.PAID
import io.github.iohyeon.cdcmv.domain.OrderStatus.REFUNDED
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CancelRowProducerTest {

    private val v1 = OrderVersion(1, 1, PAID, "100.00".toBigDecimal())
    private val v2 = OrderVersion(1, 2, PAID, "70.00".toBigDecimal())
    private val v3 = OrderVersion(1, 3, REFUNDED, "70.00".toBigDecimal())

    @Test
    fun `첫 버전은 새 행만 보낸다`() {
        assertThat(CancelRowProducer(listOf(v1, v2)).changesFor(v1)).containsExactly(SignedChange(v1, 1))
    }

    @Test
    fun `새 버전은 바로 앞 버전의 취소 행과 새 행을 한 묶음으로 보낸다`() {
        assertThat(CancelRowProducer(listOf(v1, v2, v3)).changesFor(v3))
            .containsExactly(SignedChange(v2, -1), SignedChange(v3, 1))
    }

    @Test
    fun `직전 버전은 도착 순서가 아니라 원천 이력에서 찾는다`() {
        // v1 이 아직 도착하지 않았어도 v2 묶음에는 v1 의 취소 행이 들어간다
        val producer = CancelRowProducer(listOf(v2, v1))
        assertThat(producer.changesFor(v2)).containsExactly(SignedChange(v1, -1), SignedChange(v2, 1))
    }

    @Test
    fun `삭제 버전은 직전 버전의 취소 행만 보낸다`() {
        val deleted = OrderVersion(1, 2, PAID, "100.00".toBigDecimal(), deleted = true)
        assertThat(CancelRowProducer(listOf(v1, deleted)).changesFor(deleted)).containsExactly(SignedChange(v1, -1))
    }
}
