#!/bin/sh
# 읽기 쪽 비용. 질의마다 버리는 1회를 실행한 뒤 5회를 실행하고, query_log 에서 회차별 값과 중앙값을 출력한다.
#   값: read_rows, read_bytes, memory_usage, query_duration_ms, 그리고 질의 결과(합계)
#   이어서 SYSTEM DROP MARK CACHE 와 SYSTEM DROP UNCOMPRESSED CACHE 뒤 1회를 따로 실행해 출력한다(cold 줄).
#   운영체제 페이지 캐시는 비우지 않으므로 cold 줄도 디스크에서 읽은 값이라고 볼 수 없다.
# 쿼리 캐시는 쓰지 않는다(use_query_cache=0). 압축 해제 캐시는 기본 설정(use_uncompressed_cache=0)대로 쓰지 않는다.
# 사용법: read.sh 표시이름   (예: unmerged, merged)
set -e
. "$(dirname "$0")/common.sh"
LABEL=${1:-run}
RUNID=$LABEL-$(date +%s)
echo "부하(시작): $(load)"
for q in final argmax naive signed latest latest_tuple refreshable; do
  sql=$(query "$q")
  for i in 0 1 2 3 4 5; do
    r=$(ch --use_query_cache=0 --query_id "$RUNID-$q-$i" -q "$sql")
  done
  ch -q "SYSTEM DROP MARK CACHE"
  ch -q "SYSTEM DROP UNCOMPRESSED CACHE"
  ch --use_query_cache=0 --query_id "$RUNID-$q-cold" -q "$sql" >/dev/null
  echo "$q | 결과 $r"
done
ch -q "SYSTEM FLUSH LOGS"
ch -q "
SELECT
  splitByChar('-', query_id)[3] AS q,
  arrayStringConcat(groupArray(toString(read_rows)), ' ') AS read_rows_1to5,
  medianExact(read_rows) AS read_rows_med,
  formatReadableSize(medianExact(read_bytes)) AS read_bytes_med,
  formatReadableSize(medianExact(memory_usage)) AS memory_med,
  arrayStringConcat(groupArray(toString(query_duration_ms)), ' ') AS ms_1to5,
  medianExact(query_duration_ms) AS ms_med
FROM (SELECT * FROM system.query_log WHERE type = 'QueryFinish' AND query_id LIKE '$RUNID-%' AND query_id NOT LIKE '%-0' AND query_id NOT LIKE '%-cold' ORDER BY event_time_microseconds)
GROUP BY q ORDER BY indexOf(['final','argmax','naive','signed','latest','latest_tuple','refreshable'], q)
FORMAT PrettyCompactMonoBlock"
echo "[cold: 마크 캐시를 비운 뒤 1회]"
ch -q "
SELECT splitByChar('-', query_id)[3] AS q, read_rows, formatReadableSize(read_bytes) AS read_bytes, formatReadableSize(memory_usage) AS memory, query_duration_ms AS ms
FROM system.query_log WHERE type = 'QueryFinish' AND query_id LIKE '$RUNID-%-cold'
ORDER BY indexOf(['final','argmax','naive','signed','latest','latest_tuple','refreshable'], q)
FORMAT PrettyCompactMonoBlock"
echo "부하(끝): $(load)"
