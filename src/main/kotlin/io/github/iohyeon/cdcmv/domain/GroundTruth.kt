package io.github.iohyeon.cdcmv.domain

import java.math.BigDecimal

/**
 * 들어간 CDC 행만으로 계산한 정답. ClickHouse 의 병합이나 FINAL 을 거치지 않으므로 검증 대상 데이터베이스에 기대지 않는다.
 *
 * 주문마다 version 이 가장 큰 행을 최신으로 보고, 그 행이 PAID 이고 삭제되지 않았으면 금액을 더한다.
 * 행의 도착 순서는 결과에 영향을 주지 않는다.
 */
class GroundTruth(rows: List<OrderVersion>) {

    private val byOrder: Map<Long, List<OrderVersion>> = rows.groupBy { it.orderId }

    private val latest: Map<Long, OrderVersion> = byOrder.mapValues { (_, versions) -> latestOf(versions) }

    /** 최신 버전 기준 PAID 합계 */
    val paidSum: BigDecimal = latest.values.filter { it.countsAsPaid }.sumOf { it.amount }.setScale(2)

    /**
     * 최신 행 한 벌을 뺀 나머지 행(이전 버전, 그리고 같은 버전의 중복 사본) 가운데 PAID 이고 삭제 표시가 없는 행의 금액 합.
     * INSERT 블록만 보는 증분 구체화 뷰가 지우지 못하고 남겨 두는 금액이다.
     */
    val supersededPaidSum: BigDecimal = byOrder.values.sumOf { versions ->
        val remaining = versions.toMutableList().apply { remove(latest.getValue(versions.first().orderId)) }
        remaining.filter { it.countsAsPaid }.sumOf { it.amount }
    }.setScale(2)

    val orders: Int = latest.size

    val changedOrders: Int = byOrder.count { (_, versions) -> versions.size > 1 }

    private fun latestOf(versions: List<OrderVersion>): OrderVersion {
        val top = versions.maxOf { it.version }
        val candidates = versions.filter { it.version == top }.distinct()
        // 같은 version 이 두 번 들어온 경우(중복 전달) 값도 같아야 최신 행이 하나로 정해진다
        check(candidates.size == 1) { "같은 version 에 다른 값: $candidates" }
        return candidates.single()
    }
}
