-- 결제 완료(PAID) 금액 합계를 읽는 질의. 테스트와 측정 스크립트가 `-- name:` 표시로 나눠 읽는다.
-- 표시의 이름은 Kotlin 의 AggregationStrategy.name 과 같아야 하고, bench 가 표시 다음 SELECT 한 줄만 읽으므로 질의는 한 줄로 쓴다.
-- 두 조건은 StrategyCatalogTest 가 확인한다.

-- name: final
-- 방식 1. 읽을 때 FINAL 로 주문마다 최신 버전만 남긴 뒤 더한다.
SELECT sum(amount) FROM {db}.orders_cdc FINAL WHERE status = 'PAID';

-- name: argmax
-- 방식 1 의 다른 형태. FINAL 없이 주문별 argMax 로 최신 버전 값을 고른 뒤 더한다.
SELECT sum(a) FROM (SELECT order_id, argMax(amount, version) AS a, argMax(status, version) AS s, argMax(is_deleted, version) AS d FROM {db}.orders_cdc GROUP BY order_id) WHERE s = 'PAID' AND d = 0;

-- name: naive
-- 방식 2. 증분 구체화 뷰가 쌓은 날짜별 합계를 더한다.
SELECT sum(amount) FROM {db}.paid_daily_naive;

-- name: signed
-- 방식 3. 취소 행과 새 행을 함께 받은 증분 구체화 뷰의 날짜별 합계를 더한다.
SELECT sum(amount) FROM {db}.paid_daily_signed;

-- name: latest
-- 방식 4. 주문별 최신 값 상태를 합친 뒤(argMaxMerge) 한 번 더 더한다.
SELECT sum(a) FROM (SELECT order_id, argMaxMerge(amount) AS a, argMaxMerge(status) AS s, argMaxMerge(is_deleted) AS d FROM {db}.order_latest GROUP BY order_id) WHERE s = 'PAID' AND d = 0;

-- name: latest_tuple
-- 방식 4 의 다른 형태. 주문별 최신 값 튜플 상태를 합친 뒤 한 번 더 더한다. 튜플의 1, 2, 3 번째는 amount, status, is_deleted 다.
SELECT sum(t.1) FROM (SELECT order_id, argMaxMerge(latest) AS t FROM {db}.order_latest_tuple GROUP BY order_id) WHERE t.2 = 'PAID' AND t.3 = 0;

-- name: refreshable
-- 방식 5. 마지막 갱신 때 계산해 둔 날짜별 합계를 더한다.
SELECT sum(amount) FROM {db}.rmv_paid_daily;
