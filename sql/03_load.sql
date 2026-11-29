-- CDC 적재 한 번. 테스트와 측정 스크립트가 version {v} = 1, 2, 3, 4 순서로, 각 버전을 {batches} 개 묶음(b = 0 부터)으로 나눠 실행한다.
-- 같은 주문의 이전 버전은 항상 먼저 들어간다. 중복, 순서 뒤바뀜, 삭제는 Kotlin 의 CdcReplayer 가 시나리오 데이터로 직접 넣는다.

-- 방식 1, 2, 4, 5 의 입력: 새 버전 행만 넣는다.
INSERT INTO {db}.orders_cdc
SELECT order_id, version, status, amount, order_date, updated_at, is_deleted
FROM {db}.source_orders
WHERE version = {v} AND order_id % {batches} = {b};

-- 방식 3 의 입력: 새 버전 행(+1)과, version 이 2 이상이면 직전 버전 행의 취소 행(-1)을 함께 넣는다.
-- 삭제 버전(is_deleted = 1)은 새 행 없이 취소 행만 넣는다. Kotlin 의 CancelRowProducer 와 같은 규칙이고, GeneratedLoadTest 가 두 결과를 비교한다.
-- 직전 버전을 version = {v} - 1 로 찾으므로 주문마다 version 이 1 부터 빈틈없이 늘어난다고 가정한다(02_generate.sql 의 데이터가 그렇다).
-- CancelRowProducer 는 이 가정 없이 원천 이력에서 version 이 더 작은 행 가운데 가장 큰 것을 찾는다.
INSERT INTO {db}.orders_signed
SELECT order_id, version, status, amount, order_date, updated_at, is_deleted, sign
FROM
(
    SELECT order_id, version, status, amount, order_date, updated_at, is_deleted, toInt8(-1) AS sign
    FROM {db}.source_orders
    WHERE version = {v} - 1 AND order_id % {batches} = {b}
      AND order_id IN (SELECT order_id FROM {db}.source_orders WHERE version = {v} AND order_id % {batches} = {b})
    UNION ALL
    SELECT order_id, version, status, amount, order_date, updated_at, is_deleted, toInt8(1) AS sign
    FROM {db}.source_orders
    WHERE version = {v} AND order_id % {batches} = {b} AND is_deleted = 0
);
