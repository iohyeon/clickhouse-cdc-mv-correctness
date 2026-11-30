#!/bin/sh
# 병합을 다시 켜고 실험 테이블을 모두 OPTIMIZE FINAL 로 한 파트씩 합친 뒤 파트 수를 출력한다.
set -e
. "$(dirname "$0")/common.sh"
ch -q "SYSTEM START MERGES"
for t in orders_cdc orders_plain orders_signed paid_daily_naive paid_daily_signed order_latest order_latest_tuple; do
  ch -q "OPTIMIZE TABLE $DB.$t FINAL"
done
ch -q "SELECT table, count() AS parts, sum(rows) AS rows FROM system.parts WHERE active AND database = '$DB' GROUP BY table ORDER BY table FORMAT PrettyCompactMonoBlock"
