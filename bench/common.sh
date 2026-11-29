# bench 스크립트가 함께 쓰는 설정. 질의는 테스트와 같은 sql/04_queries.sql 에서 읽는다.
cd "$(dirname "$0")/.." || exit 1
IMAGE=clickhouse/clickhouse-server:25.8.33.6
NAME=chmv
DB=bench
ch() { docker exec -i "$NAME" clickhouse-client "$@"; }
# sql 파일의 {키} 를 바꿔 여러 문장을 실행한다. 사용법: run_file 파일 키=값 ...
# 환경 변수 CH_OPTS 의 클라이언트 옵션(예: --log_comment=load)을 함께 넘긴다.
run_file() {
  f=$1; shift
  text=$(grep -v '^[[:space:]]*--' "$f")
  for kv in "$@"; do text=$(printf '%s' "$text" | sed "s/{${kv%%=*}}/${kv#*=}/g"); done
  # shellcheck disable=SC2086
  printf '%s\n' "$text" | ch -n $CH_OPTS
}
query() {
  awk -v n="$1" '$0 == "-- name: " n {f=1; next} f && /^SELECT/ {sub(/;$/, ""); print; exit}' sql/04_queries.sql | sed "s/{db}/$DB/g"
}
load() { uptime | sed 's/.*load averages*: //'; }
