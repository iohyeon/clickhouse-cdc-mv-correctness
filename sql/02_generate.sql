-- 주문 {n} 건의 버전 이력을 source_orders 에 만든다. 값은 order_id 의 해시로 정해 실행할 때마다 같다.
--   모든 주문은 version 1 에서 PAID 로 시작한다. 금액은 10.00 이상 999.99 이하.
--   주문의 약 30%는 뒤에 버전이 1개에서 3개 더 붙는다(마지막 버전 2, 3, 4).
--   중간 버전은 부분 취소로 보고 PAID 를 유지한 채 처음 금액의 10%씩 줄어든다.
--   변경이 붙은 주문의 절반은 마지막 버전에서 REFUNDED 가 된다. 이때 금액은 직전 버전 금액을 그대로 두고 상태만 바꾼다.
--   order_date 는 2026-11-01 부터 30일에 고르게 나눈다. 삭제(is_deleted)는 이 데이터에 넣지 않고 경계 사례 테스트에서만 다룬다.

INSERT INTO {db}.source_orders
SELECT
    order_id,
    v AS version,
    if(refund AND v = maxv, 'REFUNDED', 'PAID') AS status,
    toDecimal64(base - toUInt64(if(refund AND v = maxv, v - 2, v - 1)) * intDiv(base, 10), 2) / 100 AS amount,
    toDate('2026-11-01') + toUInt16(order_id % 30) AS order_date,
    toDateTime('2026-11-01 00:00:00', 'UTC') + toUInt32(order_id % 86400) + toUInt32(v * 3600) AS updated_at,
    0 AS is_deleted
FROM
(
    SELECT
        number + 1 AS order_id,
        sipHash64(order_id, 'changed') % 10 < 3 AS changed,
        if(changed, 2 + sipHash64(order_id, 'extra') % 3, 1) AS maxv,
        changed AND sipHash64(order_id, 'refund') % 2 = 0 AS refund,
        1000 + sipHash64(order_id, 'amount') % 99000 AS base
    FROM numbers({n})
)
ARRAY JOIN range(1, toUInt64(maxv) + 1) AS v;
