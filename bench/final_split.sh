#!/bin/sh
# FINAL 질의의 read_rows 가 테이블 행 수보다 큰 이유를 확인한다.
# 같은 FINAL 질의를 max_threads 1, 2, 4, 8 과 기본값으로 실행해 read_rows 를 비교하고,
# 기본값 실행 파이프라인에서 키 범위 분할(FilterSortedStreamByRange) 단계 수를 보여 준다.
# 병합 전과 병합 뒤에 한 번씩 실행한다(all.sh).
set -e
. "$(dirname "$0")/common.sh"
ID=split-$(date +%s)
SQL=$(query final)
echo "rows in orders_cdc: $(ch -q "SELECT count() FROM $DB.orders_cdc"), active parts: $(ch -q "SELECT count() FROM system.parts WHERE active AND database = '$DB' AND table = 'orders_cdc'")"
for t in 1 2 4 8; do
  ch --use_query_cache=0 --max_threads=$t --query_id "$ID-threads$t" -q "$SQL" >/dev/null
done
ch --use_query_cache=0 --query_id "$ID-threadsdefault" -q "$SQL" >/dev/null
ch -q "SYSTEM FLUSH LOGS"
ch -q "SELECT query_id, Settings['max_threads'] AS max_threads, read_rows, ProfileEvents['SelectedMarks'] AS marks, query_duration_ms FROM system.query_log WHERE type = 'QueryFinish' AND query_id LIKE '$ID-%' ORDER BY event_time_microseconds FORMAT PrettyCompactMonoBlock"
echo "FilterSortedStreamByRange count in pipeline: $(ch -q "EXPLAIN PIPELINE $SQL" | grep -c FilterSortedStreamByRange)"
