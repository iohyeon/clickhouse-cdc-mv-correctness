#!/bin/sh
# 측정용 ClickHouse 컨테이너(chmv)를 띄우고 주문 N 건(기본 100만)을 만들어 버전 순서대로 적재한다.
#   N: 주문 수, BATCHES: 버전 하나를 나눠 넣는 INSERT 횟수(기본 10)
#   PORT: 지정하면 HTTP 포트(8123)를 이 번호로 열어 브라우저에서 http://localhost:PORT/play 로 질의할 수 있다
# 모든 테이블의 병합을 멈춘 채 적재한다(SYSTEM STOP MERGES). 병합 전 상태를 read.sh 로 먼저 재고, merge.sh 로 병합한 뒤 다시 잰다.
# 적재 비용 비교용으로, 구체화 뷰가 걸리지 않은 같은 구조의 테이블 orders_plain 에도 같은 행을 같은 순서로 넣는다.
# 적재 INSERT 는 log_comment='load' 로 표시해 insert_cost.sh 가 query_log 에서 찾는다.
set -e
. "$(dirname "$0")/common.sh"
N=${N:-1000000}
BATCHES=${BATCHES:-10}
docker rm -f "$NAME" >/dev/null 2>&1 || true
docker run -d --name "$NAME" --ulimit nofile=262144:262144 ${PORT:+-p "$PORT:8123"} -e CLICKHOUSE_SKIP_USER_SETUP=1 "$IMAGE" >/dev/null
until ch -q "SELECT 1" >/dev/null 2>&1; do sleep 1; done
echo "version: $(ch -q 'SELECT version()')"
echo "N=$N BATCHES=$BATCHES"
run_file sql/01_schema.sql db=$DB
ch -q "CREATE TABLE $DB.orders_plain AS $DB.orders_cdc"
ch -q "SYSTEM STOP MERGES"
run_file sql/02_generate.sql db=$DB n=$N
MAXV=$(ch -q "SELECT max(version) FROM $DB.source_orders")
for v in $(seq 1 "$MAXV"); do
  b=0
  while [ "$b" -lt "$BATCHES" ]; do
    CH_OPTS=--log_comment=load run_file sql/03_load.sql db=$DB v=$v batches=$BATCHES b=$b
    ch --log_comment=load -q "INSERT INTO $DB.orders_plain SELECT order_id, version, status, amount, order_date, updated_at, is_deleted FROM $DB.source_orders WHERE version = $v AND order_id % $BATCHES = $b"
    b=$((b + 1))
  done
done
echo "source_orders rows: $(ch -q "SELECT count() FROM $DB.source_orders"), orders: $(ch -q "SELECT uniqExact(order_id) FROM $DB.source_orders"), changed orders: $(ch -q "SELECT countIf(c > 1) FROM (SELECT count() c FROM $DB.source_orders GROUP BY order_id)")"
echo "loaded"
