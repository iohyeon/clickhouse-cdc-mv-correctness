#!/bin/sh
# 갱신형 구체화 뷰를 3회 갱신하고, 회차마다 system.view_refreshes 의 소요 시간, 읽은 행, 쓴 행과
# query_log 에 남는 갱신용 INSERT 의 메모리를 출력한다.
set -e
. "$(dirname "$0")/common.sh"
for i in 1 2 3; do
  ch -q "SYSTEM REFRESH VIEW $DB.rmv_paid_daily"
  ch -q "SYSTEM WAIT VIEW $DB.rmv_paid_daily"
  ch -q "SELECT 'refresh $i', last_success_duration_ms, read_rows, formatReadableSize(read_bytes), written_rows FROM system.view_refreshes WHERE database = '$DB' FORMAT TSV"
done
ch -q "SYSTEM FLUSH LOGS"
echo "[갱신용 INSERT, 최근 3회]"
ch -q "
SELECT event_time, query_duration_ms, read_rows, formatReadableSize(read_bytes) AS read_bytes, formatReadableSize(memory_usage) AS memory
FROM system.query_log
WHERE type = 'QueryFinish' AND query_kind = 'Insert' AND query LIKE 'INSERT INTO $DB.\`.tmp.inner_id.%'
ORDER BY event_time_microseconds DESC LIMIT 3 FORMAT PrettyCompactMonoBlock"
