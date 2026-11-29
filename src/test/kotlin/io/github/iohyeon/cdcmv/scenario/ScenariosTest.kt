package io.github.iohyeon.cdcmv.scenario

import io.github.iohyeon.cdcmv.domain.GroundTruth
import io.github.iohyeon.cdcmv.domain.SignedChange
import io.github.iohyeon.cdcmv.scenario.Scenarios.control
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * 손으로 정한 시나리오의 입력을 데이터베이스 없이 확인한다.
 * 정답은 손 계산 값과 같아야 하고, 방식 3 에 보내는 묶음은 생산자 규칙에서 나온 것이어야 한다.
 */
class ScenariosTest {

    private fun ScriptedDeliveries.order(version: Long) = deliveries.first { it != control && it.version == version }

    @Test
    fun `중복 전달 시나리오의 정답은 100 이고 v2 묶음이 두 번 나간다`() {
        val s = Scenarios.duplicate
        val (v1, v2) = s.order(1) to s.order(2)

        assertThat(GroundTruth(s.deliveries).paidSum).isEqualByComparingTo("100.00") // 30 + 70
        assertThat(s.signedBatches()).containsExactly(
            listOf(SignedChange(control, 1)),
            listOf(SignedChange(v1, 1)),
            listOf(SignedChange(v1, -1), SignedChange(v2, 1)),
            listOf(SignedChange(v1, -1), SignedChange(v2, 1)),
        )
    }

    @Test
    fun `순서 뒤바뀜 시나리오의 정답은 30 이고 v2 묶음이 v1 보다 먼저 나간다`() {
        val s = Scenarios.outOfOrder
        val (v1, v2) = s.order(1) to s.order(2)

        assertThat(GroundTruth(s.deliveries).paidSum).isEqualByComparingTo("30.00")
        assertThat(s.signedBatches()).containsExactly(
            listOf(SignedChange(control, 1)),
            listOf(SignedChange(v1, -1), SignedChange(v2, 1)),
            listOf(SignedChange(v1, 1)),
        )
    }

    @Test
    fun `삭제 시나리오의 정답은 30 이고 삭제는 취소 행만 보낸다`() {
        val s = Scenarios.delete
        val v1 = s.order(1)

        assertThat(GroundTruth(s.deliveries).paidSum).isEqualByComparingTo("30.00")
        assertThat(s.signedBatches()).containsExactly(
            listOf(SignedChange(control, 1)),
            listOf(SignedChange(v1, 1)),
            listOf(SignedChange(v1, -1)),
        )
    }

    @Test
    fun `시나리오마다 데이터베이스 이름이 겹치지 않는다`() {
        assertThat(Scenarios.all.map { it.key }).doesNotHaveDuplicates()
    }
}
