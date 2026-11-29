package io.github.iohyeon.cdcmv.scenario

import io.github.iohyeon.cdcmv.domain.CancelRowProducer
import io.github.iohyeon.cdcmv.domain.OrderVersion
import io.github.iohyeon.cdcmv.domain.SignedChange

/** CDC 가 변경을 ClickHouse 에 전달하는 방식 하나. 입력 데이터만 담고, 기대 결과는 테스트가 정한다 */
sealed interface DeliveryScenario {
    /** 데이터베이스 이름에 붙이는 식별자 */
    val key: String

    /** 결과 출력에 쓰는 이름 */
    val label: String
}

/**
 * sql/02_generate.sql 로 주문 [orders] 건의 버전 이력을 만들고, sql/03_load.sql 로 version 1, 2, 3, 4 순서대로 넣는다.
 * 버전 하나는 [batches] 번의 INSERT 로 나눠 넣는다. 같은 주문의 이전 버전은 항상 먼저 들어간다.
 */
data class GeneratedInOrder(
    override val key: String,
    override val label: String,
    val orders: Int,
    val batches: Int,
) : DeliveryScenario

/**
 * 손으로 정한 전달 순서. [deliveries] 의 행 하나가 orders_cdc 에 대한 INSERT 한 번이다.
 * 같은 행이 두 번 있으면 중복 전달, 높은 버전이 앞에 있으면 순서 뒤바뀜이다.
 */
data class ScriptedDeliveries(
    override val key: String,
    override val label: String,
    val deliveries: List<OrderVersion>,
) : DeliveryScenario {

    /** 방식 3 의 입력. 전달마다 생산자가 orders_signed 에 보내는 묶음(INSERT 한 번)이다 */
    fun signedBatches(): List<List<SignedChange>> {
        val producer = CancelRowProducer(deliveries)
        return deliveries.map(producer::changesFor)
    }
}
