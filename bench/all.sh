#!/bin/sh
# README 의 측정 순서를 처음부터 끝까지 한 번 실행하고 표준 출력으로 보낸다.
# 사용법: ./bench/all.sh 표시이름 > results/bench-날짜-run1.txt
# 머리 줄의 시각은 로캘에 따라 글자가 바뀌지 않도록 LC_ALL=C 로 찍는다.
set -e
dir=$(dirname "$0")
echo "=== ${1:-run} $(LC_ALL=C date '+%Y-%m-%d %H:%M:%S %Z') ==="
echo "부하(회차 시작): $(uptime | sed 's/.*load averages*: //')"
"$dir/up.sh"
"$dir/env.sh"
"$dir/insert_cost.sh"
"$dir/refresh.sh"
"$dir/read.sh" unmerged
"$dir/final_split.sh"
"$dir/merge.sh"
"$dir/refresh.sh"
"$dir/read.sh" merged
"$dir/final_split.sh"
docker rm -f chmv
