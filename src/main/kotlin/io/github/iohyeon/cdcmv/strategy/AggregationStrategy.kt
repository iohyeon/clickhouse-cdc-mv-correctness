package io.github.iohyeon.cdcmv.strategy

/** CDC 행을 받는 테이블. 정의는 sql/01_schema.sql 에 있다 */
enum class CdcTable(val table: String) {
    /** ReplacingMergeTree(version, is_deleted). 변경마다 새 버전 행만 받는다 */
    VERSIONED("orders_cdc"),

    /** VersionedCollapsingMergeTree(sign, version). 취소 행(-1)과 새 행(+1)을 함께 받는다 */
    SIGNED("orders_signed"),
}

/** 읽는 값을 최신 상태로 맞추는 시점 */
enum class Upkeep {
    /** 읽을 때마다 원본 테이블에서 계산한다 */
    READ_TIME,

    /** INSERT 블록마다 증분 구체화 뷰가 대상 테이블에 결과를 더한다 */
    INSERT_TRIGGER,

    /** 갱신 단계(SYSTEM REFRESH VIEW)를 거쳐야 새 변경이 보인다 */
    REFRESH,
}

/**
 * 결제 완료(PAID) 금액 합계를 얻는 방식 하나. 각 방식의 설명은 구현 객체의 주석과 README 에 있다.
 *
 * SQL 은 여기에 두지 않는다. 읽기 질의는 sql/04_queries.sql 의 `-- name: <name>` 구간에, 테이블과 뷰는 sql/01_schema.sql 에 있고,
 * 테스트와 bench 셸 스크립트가 같은 파일을 읽는다. 둘이 서로 맞는지는 StrategyCatalogTest 가 확인한다.
 */
sealed interface AggregationStrategy {
    /** sql/04_queries.sql 의 질의 이름. 결과 출력에도 이 이름을 쓴다 */
    val name: String

    /** 이 방식이 입력으로 쓰는 CDC 테이블 */
    val input: CdcTable

    /** 읽기 질의가 읽는 테이블. 증분 뷰와 갱신형 뷰는 그 뷰가 쓰는 대상 테이블이다 */
    val readsFrom: String

    val upkeep: Upkeep

    val needsRefresh: Boolean get() = upkeep == Upkeep.REFRESH

    companion object {
        /** 결과 출력 순서. bench/read.sh 의 질의 순서와 같다 */
        val all: List<AggregationStrategy> by lazy {
            listOf(QueryTimeFinal, QueryTimeArgMax, NaiveIncrementalMv, SignedCancelRowMv, LatestStateMv, LatestTupleStateMv, RefreshableMv)
        }
    }
}
