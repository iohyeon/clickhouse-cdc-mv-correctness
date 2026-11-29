-- 실험 테이블과 집계 방식 다섯 가지(방식 4 는 상태를 잡는 형태 두 개). {db} 는 테스트와 측정 스크립트가 데이터베이스 이름으로 바꾼다.
-- 테스트는 시나리오마다 데이터베이스를 따로 만들어 이 파일을 그대로 실행한다.

CREATE DATABASE IF NOT EXISTS {db};

-- 원천 쪽 주문 테이블(복제 원본 역할). 적재 스크립트가 여기서 버전별로 꺼내 CDC 테이블에 넣는다. 뷰는 걸지 않는다.
CREATE TABLE {db}.source_orders
(
    order_id   UInt64,
    version    UInt64,
    status     String,
    amount     Decimal(18, 2),
    order_date Date,
    updated_at DateTime,
    is_deleted UInt8
)
ENGINE = MergeTree
ORDER BY (order_id, version);

-- CDC 가 변경을 새 버전 행으로 넣는 테이블. 같은 order_id 의 행은 병합 때나 FINAL 로 읽을 때 version 이 가장 큰 것만 남고,
-- 그 행의 is_deleted 가 1 이면 FINAL 결과에서 빠진다.
CREATE TABLE {db}.orders_cdc
(
    order_id   UInt64,
    version    UInt64,
    status     String,
    amount     Decimal(18, 2),
    order_date Date,
    updated_at DateTime,
    is_deleted UInt8
)
ENGINE = ReplacingMergeTree(version, is_deleted)
ORDER BY order_id;

-- 방식 2. 증분 구체화 뷰로 결제 완료 금액을 날짜별로 더한다. 뷰는 INSERT 된 블록만 보므로 예전 버전 행을 지울 수 없다.
CREATE TABLE {db}.paid_daily_naive
(
    order_date Date,
    amount     Decimal(38, 2)
)
ENGINE = SummingMergeTree
ORDER BY order_date;

CREATE MATERIALIZED VIEW {db}.mv_paid_daily_naive TO {db}.paid_daily_naive AS
SELECT order_date, sum(amount) AS amount
FROM {db}.orders_cdc
WHERE status = 'PAID' AND is_deleted = 0
GROUP BY order_date;

-- 방식 3. 생산자가 이전 행을 알고 있어 변경마다 취소 행(sign = -1, 이전 값)과 새 행(sign = +1)을 함께 보내는 경우.
-- 삭제 버전은 새 행(+1)을 보내지 않는다. 직전 버전이 삭제 행이면 그 취소 행(-1)은 더한 적 없는 금액이므로 뷰에서 거른다.
CREATE TABLE {db}.orders_signed
(
    order_id   UInt64,
    version    UInt64,
    status     String,
    amount     Decimal(18, 2),
    order_date Date,
    updated_at DateTime,
    is_deleted UInt8,
    sign       Int8
)
ENGINE = VersionedCollapsingMergeTree(sign, version)
ORDER BY order_id;

CREATE TABLE {db}.paid_daily_signed
(
    order_date Date,
    amount     Decimal(38, 2)
)
ENGINE = SummingMergeTree
ORDER BY order_date;

CREATE MATERIALIZED VIEW {db}.mv_paid_daily_signed TO {db}.paid_daily_signed AS
SELECT order_date, sum(amount * sign) AS amount
FROM {db}.orders_signed
WHERE status = 'PAID' AND is_deleted = 0
GROUP BY order_date;

-- 방식 4. 합계 대신 주문마다 최신 버전의 값을 상태(argMaxState)로 보관한다. 합계는 읽을 때 한 번 더 집계해야 한다.
CREATE TABLE {db}.order_latest
(
    order_id   UInt64,
    order_date SimpleAggregateFunction(any, Date),
    amount     AggregateFunction(argMax, Decimal(18, 2), UInt64),
    status     AggregateFunction(argMax, String, UInt64),
    is_deleted AggregateFunction(argMax, UInt8, UInt64)
)
ENGINE = AggregatingMergeTree
ORDER BY order_id;

CREATE MATERIALIZED VIEW {db}.mv_order_latest TO {db}.order_latest AS
SELECT
    order_id,
    any(order_date)                 AS order_date,
    argMaxState(amount, version)    AS amount,
    argMaxState(status, version)    AS status,
    argMaxState(is_deleted, version) AS is_deleted
FROM {db}.orders_cdc
GROUP BY order_id;

-- 방식 4 의 다른 형태. 최신 값 세 개를 튜플 하나로 묶어 argMaxState 한 번으로 보관한다.
-- 컬럼마다 argMax 를 따로 두면 version 이 같은 행이 둘일 때 컬럼마다 다른 행을 고를 수 있지만, 튜플은 한 행의 값을 함께 고른다.
CREATE TABLE {db}.order_latest_tuple
(
    order_id   UInt64,
    order_date SimpleAggregateFunction(any, Date),
    latest     AggregateFunction(argMax, Tuple(Decimal(18, 2), String, UInt8), UInt64)
)
ENGINE = AggregatingMergeTree
ORDER BY order_id;

CREATE MATERIALIZED VIEW {db}.mv_order_latest_tuple TO {db}.order_latest_tuple AS
SELECT
    order_id,
    any(order_date)                                           AS order_date,
    argMaxState(tuple(amount, status, is_deleted), version)   AS latest
FROM {db}.orders_cdc
GROUP BY order_id;

-- 방식 5. 주기적으로 FINAL 집계를 다시 계산해 결과 전체를 바꾸는 갱신형 구체화 뷰.
-- 테스트가 갱신 시점을 직접 정하도록 EMPTY 로 만들고 간격을 하루로 둔다. 갱신은 SYSTEM REFRESH VIEW 로 일으킨다.
CREATE MATERIALIZED VIEW {db}.rmv_paid_daily
REFRESH AFTER 1 DAY
ENGINE = MergeTree
ORDER BY order_date
EMPTY
AS
SELECT order_date, sum(amount) AS amount
FROM {db}.orders_cdc FINAL
WHERE status = 'PAID'
GROUP BY order_date;
