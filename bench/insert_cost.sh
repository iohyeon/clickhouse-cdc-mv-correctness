#!/bin/sh
# 적재 쪽 비용. up.sh 가 log_comment='load' 로 남긴 INSERT 를 query_log 와 query_views_log 에서 모으고, 테이블별 파트 수를 출력한다.
#   [INSERT] 대상 테이블별 INSERT 횟수, written_rows 합(구체화 뷰가 쓴 행 포함 여부는 아래 뷰별 값과 비교해 판단), 소요 시간 합, 최대 메모리
#   [VIEW]   구체화 뷰별로 읽은 행, 쓴 행, 뷰 처리 시간 합
#   [PARTS]  활성 파트 수와 행 수, 디스크 크기
set -e
. "$(dirname "$0")/common.sh"
ch -q "SYSTEM FLUSH LOGS"
echo "[INSERT]"
ch -q "
SELECT extract(query, 'INSERT INTO ([a-z_.]+)') AS target, count() AS inserts, sum(written_rows) AS written_rows,
       sum(query_duration_ms) AS duration_ms_sum, formatReadableSize(max(memory_usage)) AS max_memory
FROM system.query_log
WHERE type = 'QueryFinish' AND log_comment = 'load' AND query_kind = 'Insert'
GROUP BY target ORDER BY target FORMAT PrettyCompactMonoBlock"
echo "[VIEW]"
ch -q "
SELECT view_name, count() AS runs, sum(read_rows) AS read_rows, sum(written_rows) AS written_rows, sum(view_duration_ms) AS view_ms_sum
FROM system.query_views_log
WHERE initial_query_id IN (SELECT query_id FROM system.query_log WHERE log_comment = 'load' AND type = 'QueryFinish')
GROUP BY view_name ORDER BY view_name FORMAT PrettyCompactMonoBlock"
echo "[PARTS]"
ch -q "
SELECT table, count() AS parts, sum(rows) AS rows, formatReadableSize(sum(bytes_on_disk)) AS on_disk
FROM system.parts WHERE active AND database = '$DB'
GROUP BY table ORDER BY table FORMAT PrettyCompactMonoBlock"
