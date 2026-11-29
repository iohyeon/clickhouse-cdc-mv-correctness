# clickhouse-cdc-mv-correctness

CDC(Change Data Capture)는 OLTP 데이터베이스의 변경을 ClickHouse에 옮길 때 기존 행을 고치지 않고 버전이 더 높은 새 행을 넣습니다. 이 테이블에 증분 구체화 뷰(Incremental Materialized View)로 합계를 걸면, 뷰는 INSERT 블록마다 실행되는 트리거라서 새 블록만 볼 수 있고 앞서 더한 이전 버전 행을 되돌리지 못합니다. 이 저장소는 실제 CDC 전달에서 생기는 중복 전달, 순서 뒤바뀜, 삭제 아래에서 어떤 집계 방식이 결제 완료 금액 합계를 정확히 유지하는지, 그리고 각 방식이 읽기와 적재에서 얼마의 비용이 드는지 확인합니다. 정확성은 테스트로 단언하고, 비용은 주문 100만 건으로 따로 측정합니다.

## 확인하려는 질문

| 질문 | 확인한 것 |
|---|---|
| 변경이 새 행으로 들어오는 테이블에 `sum` 증분 뷰를 걸면 틀리는가 | 틀립니다. 1만 건 데이터에서 정답 4,166,466.15에 대해 뷰 합계는 6,999,531.98이었습니다. 뷰 합계는 들어간 PAID 행 전체의 금액 합과 같았고, 정답과의 차이 2,833,065.83은 최신 버전이 아닌 PAID 행의 금액 합입니다 |
| 원본 테이블을 병합(`OPTIMIZE FINAL`)하면 뷰 합계도 맞아지는가 | 맞아지지 않습니다. 뷰 대상 테이블에는 이미 더해진 값이 남습니다. 원본을 FINAL 없이 읽은 합계는 병합 뒤 정답이 되었지만, 이 데이터에 삭제가 없고 파티션이 하나라서 그렇습니다. `CLEANUP` 없는 `OPTIMIZE FINAL`은 최신 행이 `is_deleted = 1`이어도 그 행을 남깁니다 |
| 취소 행(sign = -1)을 함께 보내면 맞는가 | 정상 순서, 순서 뒤바뀜, 삭제에서는 맞고, 같은 묶음이 두 번 전달되면 틀립니다 |
| 주문마다 최신 값 상태(`argMaxState`)를 쌓으면 읽기 비용이 줄어드는가 | 결과는 맞지만, 측정한 조건에서는 FINAL 질의보다 읽은 행은 적은 대신 읽은 바이트가 많고 더 느렸습니다. 상태를 튜플 하나로 묶으면 바이트는 절반 아래로 줄었지만 시간은 더 늘었습니다 |
| 갱신형 구체화 뷰(Refreshable Materialized View)는 실험 기능인가 | 25.8에서는 실험 기능 설정 없이 만들어지고, 갱신 뒤 들어온 변경은 다음 갱신 전까지 반영되지 않습니다 |

## 설계 의도

다섯 가지 방식(질의 일곱 개)은 ClickHouse가 "최신 버전만 남긴다"를 언제, 어디서 처리하는지에 따라 나뉩니다. 읽을 때 처리하는 방식(1), 적재 때 처리하려다 실패하는 방식(2), 생산자가 처리해 보내는 방식(3), 적재 때 상태로 쌓고 읽을 때 마무리하는 방식(4), 주기적으로 다시 계산하는 방식(5)입니다. 방식 1과 방식 4는 형태를 두 가지씩 시험했습니다. 각 방식이 기대는 개념은 다음과 같습니다.

| 개념 | 이 실험에서의 의미 |
|---|---|
| MergeTree 파트와 백그라운드 병합 | INSERT 한 번이 새 파트 하나가 되고, 같은 키의 행은 병합이 일어나기 전까지 여러 파트에 따로 있습니다. 병합 시점은 보장되지 않습니다 |
| `ReplacingMergeTree(version, is_deleted)`와 `FINAL` | 병합 때 같은 정렬 키의 행 중 version이 가장 큰 행만 남기고, 그 행의 `is_deleted`가 1이면 `FINAL` 결과에서 뺍니다. 병합 전에도 맞는 결과가 필요하면 읽을 때 `FINAL`로 같은 처리를 합니다(방식 1) |
| 증분 구체화 뷰 | 원본 테이블에 대한 INSERT 트리거입니다. 들어온 블록에 대해서만 질의를 실행하고, 블록 안에서 부분 집계한 결과를 대상 테이블에 새 행으로 넣습니다. 원본의 다른 파트는 보지 않습니다(방식 2, 3, 4) |
| `AggregatingMergeTree`와 `-State`, `-Merge` | 뷰가 최종 값 대신 집계 중간 상태(`argMaxState`)를 쓰고, 병합이나 읽기 질의의 `argMaxMerge`가 상태를 합칩니다(방식 4) |
| `VersionedCollapsingMergeTree`와 sign 행 | 이전 상태를 취소하는 행(sign = -1)과 새 상태 행(+1)을 함께 넣어, 합계에서 `amount * sign`이 이전 금액을 빼게 합니다. 생산자가 이전 값을 알고 있어야 합니다(방식 3) |
| 갱신형 구체화 뷰와 지연 | 정해진 주기나 `SYSTEM REFRESH VIEW`로 질의 전체를 다시 실행해 결과를 바꿉니다. 갱신 사이에 들어온 변경은 보이지 않습니다(방식 5) |
| at-least-once 전달 | CDC 파이프라인은 실패 뒤 재시도로 같은 변경을 다시 보낼 수 있고, 파티션이나 재시도 때문에 높은 버전이 먼저 도착할 수 있습니다 |

비교한 방식과 읽기 질의 이름은 다음과 같습니다. 질의는 [`sql/04_queries.sql`](sql/04_queries.sql), 테이블과 뷰는 [`sql/01_schema.sql`](sql/01_schema.sql)에 있습니다.

| 이름 | 방식 | 입력 테이블 | 읽는 테이블 |
|---|---|---|---|
| `final`, `argmax` | 1. 읽을 때 `FINAL`로, 또는 주문별 `argMax(..., version)`으로 최신 버전만 남겨 더합니다 | `orders_cdc` | `orders_cdc` |
| `naive` | 2. 증분 뷰가 `status = 'PAID' AND is_deleted = 0`인 행의 금액을 날짜별 `SummingMergeTree`에 더합니다 | `orders_cdc` | `paid_daily_naive` |
| `signed` | 3. 생산자가 변경마다 직전 행의 취소 행과 새 행을 보내고, 증분 뷰가 `sum(amount * sign)`을 더합니다 | `orders_signed` | `paid_daily_signed` |
| `latest` | 4. 증분 뷰가 주문마다 `argMaxState(amount, version)`, `argMaxState(status, version)`, `argMaxState(is_deleted, version)`을 쌓고, 읽을 때 `argMaxMerge`로 주문별 최신 값을 만든 뒤 한 번 더 더합니다 | `orders_cdc` | `order_latest` |
| `latest_tuple` | 4의 다른 형태. 증분 뷰가 주문마다 `argMaxState(tuple(amount, status, is_deleted), version)` 상태 하나를 쌓고, 읽을 때 `argMaxMerge`로 최신 튜플을 만든 뒤 한 번 더 더합니다 | `orders_cdc` | `order_latest_tuple` |
| `refreshable` | 5. 갱신할 때마다 `orders_cdc FINAL`의 날짜별 합계를 다시 계산해 결과 전체를 바꿉니다 | `orders_cdc` | `rmv_paid_daily` |

방식 3은 생산자가 이전 행의 값을 알고 있어야 쓸 수 있습니다. ClickPipes의 Postgres CDC 문서는 갱신을 "더 높은 `_peerdb_version`을 가진 행의 삽입", 삭제를 "`_peerdb_is_deleted`를 표시한 새 버전 행의 삽입"으로 설명하고, 이전 값을 담은 취소 행을 보낸다는 설명은 없습니다. 이 저장소의 방식 3 입력은 테스트와 적재 스크립트가 직접 만들어 넣습니다.

## 아키텍처

### 데이터 흐름

```mermaid
flowchart LR
    SRC["source_orders<br/>버전 이력(02_generate.sql)"] --> REP["CdcReplayer<br/>버전 순서, 묶음 INSERT"]
    SCN["시나리오 데이터<br/>중복, 순서 뒤바뀜, 삭제"] --> REP
    REP -->|새 버전 행| CDC[("orders_cdc<br/>ReplacingMergeTree")]
    REP -->|"취소 행(-1)과 새 행(+1)"| SGN[("orders_signed<br/>VersionedCollapsingMergeTree")]
    CDC -->|mv_paid_daily_naive| NAIVE[("paid_daily_naive<br/>SummingMergeTree")]
    CDC -->|mv_order_latest| LATEST[("order_latest<br/>AggregatingMergeTree")]
    CDC -->|mv_order_latest_tuple| LTUP[("order_latest_tuple<br/>AggregatingMergeTree")]
    SGN -->|mv_paid_daily_signed| SIGNED[("paid_daily_signed<br/>SummingMergeTree")]
    CDC -.->|갱신 때 FINAL 집계| RMV[("rmv_paid_daily<br/>갱신형 뷰")]
    CDC --> Q1["final, argmax"]
    NAIVE --> Q2["naive"]
    SIGNED --> Q3["signed"]
    LATEST --> Q4["latest"]
    LTUP --> Q6["latest_tuple"]
    RMV --> Q5["refreshable"]
```

실선 화살표의 뷰는 INSERT 블록마다 실행되고, 점선은 갱신 단계에서만 실행됩니다. 오른쪽 끝은 `sql/04_queries.sql`의 질의 이름입니다.

### 코드 계층

```mermaid
flowchart TD
    TEST["테스트<br/>단위 테스트, 통합 테스트, 조합 표 테스트"] --> INFRA
    TEST --> SCEN
    TEST --> STRAT
    TEST --> DOMAIN
    INFRA["infra<br/>ClickHouseClient, SqlScript, ExperimentDatabase, CdcReplayer"] --> STRAT
    INFRA --> SCEN["scenario<br/>DeliveryScenario, Scenarios"]
    INFRA --> DOMAIN
    STRAT["strategy<br/>AggregationStrategy 와 방식 다섯 가지의 질의 일곱 개"]
    SCEN --> DOMAIN["domain<br/>OrderVersion, GroundTruth, CancelRowProducer"]
    INFRA -.->|읽음| SQL["sql/*.sql"]
    BENCH["bench/*.sh"] -.->|읽음| SQL
```

화살표는 `import`가 가리키는 방향입니다. `strategy`와 `domain`은 다른 계층을 가져오지 않습니다.

계층은 실험에서 서로 독립이어야 하는 경계를 따라 나눴습니다.

- `domain`은 JDBC를 모릅니다. 정답(`GroundTruth`)이 검증 대상인 데이터베이스의 병합이나 `FINAL`에 기대면 같은 오류를 정답도 함께 가질 수 있기 때문입니다. 취소 행을 만드는 생산자 규칙(`CancelRowProducer`)도 순수 함수로 여기에 둡니다.
- `strategy`는 방식마다 질의 이름, 입력 테이블, 읽는 테이블, 최신 상태를 맞추는 시점(읽을 때, INSERT 때, 갱신 때)만 선언하고 SQL 문자열을 갖지 않습니다. SQL은 `sql/` 파일 하나가 원본이고, 테스트와 `bench/` 셸 스크립트가 같은 파일을 읽습니다. 방식 정의와 SQL이 서로 맞는지는 `StrategyCatalogTest`가 데이터베이스 없이 확인합니다.
- `scenario`는 전달 방식을 행 목록이라는 데이터로 표현합니다. 기대 결과는 테스트 쪽 표 한 곳에 두고, 시나리오와 방식의 조합 테스트는 그 표에서 만들어집니다.
- `infra`만 데이터베이스와 연결됩니다. Testcontainers는 `src/main`에 없고 테스트 쪽 `ClickHouseFixture`에만 있습니다.

### INSERT 블록 하나가 뷰를 실행하는 순서

```mermaid
sequenceDiagram
    participant R as CdcReplayer
    participant C as orders_cdc
    participant N as mv_paid_daily_naive
    participant L as mv_order_latest
    R->>C: INSERT 블록(주문 1 의 v2, PAID 70)
    C->>C: 새 파트 기록(v1 이 든 파트와 병합 전까지 따로 있음)
    C->>N: 같은 블록만 전달
    N->>N: 블록 안에서 날짜별 sum 후 paid_daily_naive 에 새 행
    C->>L: 같은 블록만 전달
    L->>L: 주문별 argMaxState 후 order_latest 에 새 상태 행(mv_order_latest_tuple 도 같은 방식)
    Note over C,N: 뷰는 v1 행을 보지 않으므로 앞서 더한 100 을 뺄 수 없습니다
    Note over C,L: 상태 행은 version 을 함께 들고 있어, 나중에 합칠 때 v2 가 이깁니다
```

## 검증 방법

정답은 ClickHouse가 아니라 Kotlin에서 계산합니다. `orders_cdc`에 들어간 행을 `FINAL` 없이 그대로 읽어 `GroundTruth`에 넘기고, 주문마다 version이 가장 큰 행이 PAID이고 삭제되지 않았으면 금액을 더합니다. 같은 version이 두 번 들어온 경우는 값까지 같아야 한 행으로 보고, 값이 다르면 정답을 정할 수 없으므로 실패합니다. 정답과 함께 "최신 행 한 벌을 뺀 나머지 PAID 행의 금액 합"(대체된 PAID 금액)을 계산합니다. 정답과 대체된 PAID 금액을 더하면 정의상 들어간 PAID 행(삭제 표시 없음) 전체의 금액 합이므로, 증분 뷰 합계가 이 값과 같다는 단언은 뷰가 모든 INSERT 블록을 정확히 한 번씩 보았고 더한 값을 한 번도 되돌리지 않았다는 확인입니다.

단언하는 것과 측정하는 것을 나눴습니다.

- 단언: 방식별 합계가 정답과 같은지, 틀리는 경우 손 계산 값과 같은지, 증분 뷰 합계가 정답에 대체된 PAID 금액을 더한 값인지, 병합 뒤에도 증분 뷰가 틀린 채 남는지, 갱신형 뷰가 실험 기능 설정 없이 만들어지고 갱신 전까지 이전 값을 보여 주는지.
- 측정: read_rows, read_bytes, 메모리, 시간, 적재 쪽 written_rows와 뷰 처리 시간. 측정값은 테스트로 단언하지 않습니다.

테스트 설계에서 정한 것은 다음과 같습니다.

- 정답을 읽는 `orders_cdc`의 병합을 멈춥니다(`SYSTEM STOP MERGES`). 병합이 돌면 이전 버전 행이 합쳐져 사라지고, 대체된 PAID 금액이 병합 시점에 따라 달라집니다(조합 표 테스트를 병합을 켠 채 돌렸을 때 이 값이 맞지 않아 실패했습니다). 같은 이유로 FINAL 없이 읽은 원본 합계도 실행마다 같아집니다. 비교하는 일곱 합계는 병합 여부와 무관합니다. 방식 3의 입력 테이블 `orders_signed`도 `GeneratedLoadTest`에서는 병합을 멈춰, 들어간 취소 행이 상쇄되지 않은 채 남게 합니다.
- 손으로 정한 시나리오에는 바뀌지 않는 대조 주문(PAID 30.00)을 넣어, 합계가 0 끼리만 비교되지 않게 합니다. 생성 데이터 시나리오는 정답이 0보다 큰지를 단언하고, `orders_cdc`에 들어간 행이 `source_orders`와 값과 개수까지 같은 행 묶음인지 확인합니다.
- 시나리오마다 데이터베이스를 따로 만들어 서로 섞이지 않게 합니다.
- 방식 3의 입력은 손으로 적지 않고 `CancelRowProducer`가 원천 이력에서 만듭니다. 직전 버전은 도착 순서가 아니라 원천 이력에서 찾으므로, 높은 버전이 먼저 도착해도 취소 행이 함께 나갑니다. 삭제 버전은 새 행(+1) 없이 취소 행만 보내고, 뷰 `mv_paid_daily_signed`는 `is_deleted = 0`인 행만 더합니다. 만든 묶음이 손 계산 묶음과 같은지는 단위 테스트(`ScenariosTest`)로 확인합니다.
- 생성 데이터는 `sql/03_load.sql`이 `orders_signed`에 넣습니다. `GeneratedLoadTest`는 `source_orders`를 `CancelRowProducer`에 통과시킨 행 묶음이 SQL 적재 뒤 `orders_signed`의 행 묶음과 값, sign, 개수까지 같은지 단언합니다(21,972행, 그중 취소 행 5,986행). SQL은 직전 버전을 `version = {v} - 1`로 찾으므로 주문마다 버전이 1부터 빈틈없이 늘어난다고 가정합니다. 생성 데이터가 이 가정을 만족하고 삭제 행이 없으므로, 이 테스트는 SQL의 삭제 규칙(`is_deleted = 0`)과 빈틈 있는 버전에서의 차이는 확인하지 못합니다.
- 갱신형 뷰는 `EMPTY`와 하루 주기로 만들어 자동 갱신이 테스트 중에 끼어들지 않게 하고, 갱신은 테스트가 `SYSTEM REFRESH VIEW`로 일으킵니다.

테스트는 77건입니다. 데이터베이스 없이 도는 단위 테스트 23건(정답 계산, 생산자 규칙, SQL 파일 읽기, 방식 정의와 SQL의 일치, 시나리오 입력)과 컨테이너를 쓰는 통합 테스트 54건(생성 데이터 1만 건 9건, 조합 표 41건, `FINAL` 동작 2건, 갱신형 뷰 2건)입니다.

## 실행 방법

필요한 것: JDK 21, Docker. Kotlin 2.0.21, Gradle 래퍼, JUnit 5, AssertJ, Testcontainers 1.20.4, clickhouse-jdbc 0.9.9를 씁니다. 테스트와 측정 모두 `clickhouse/clickhouse-server:25.8.33.6` 이미지를 씁니다.

테스트 전체(이미지를 내려받은 뒤 1분 안팎)

```bash
./gradlew test
```

데이터베이스 없이 단위 테스트만

```bash
./gradlew test --tests '*.domain.*' --tests '*.strategy.*' --tests '*.scenario.*' --tests '*.infra.*'
```

테스트는 확인한 합계를 `RESULT |` 줄로 출력합니다. 아래 결과 표의 테스트 값은 이 출력에서 옮겼습니다.

측정(주문 100만 건, 5분 안팎)

```bash
./bench/up.sh            # 측정용 컨테이너 chmv 를 띄우고 병합을 멈춘 채 적재한다(기본 N=1000000, BATCHES=10)
./bench/env.sh           # 장비, Docker, ClickHouse 설정
./bench/insert_cost.sh   # 적재 쪽: INSERT 별 written_rows 와 시간, 뷰별 쓴 행, 테이블별 파트 수
./bench/refresh.sh       # 갱신형 뷰 3회 갱신의 시간과 읽은 행
./bench/read.sh unmerged # 읽기 쪽: 질의마다 버리는 1회 뒤 5회, 이어서 마크 캐시를 비운 뒤 1회
./bench/merge.sh         # 병합을 켜고 모든 테이블을 OPTIMIZE FINAL
./bench/refresh.sh
./bench/read.sh merged
./bench/final_split.sh   # FINAL 질의의 read_rows 를 max_threads 기본값과 1 로 비교
docker rm -f chmv
```

주문 수와 묶음 수는 환경 변수로 바꿉니다(예: `N=100000 BATCHES=4 ./bench/up.sh`). 위 순서 전체는 `./bench/all.sh 표시이름 > results/파일`로 한 번에 실행할 수 있고, 결과 파일은 이 스크립트로 만들었습니다.

- 읽기 측정값(`read_rows`, `read_bytes`, `memory_usage`, `query_duration_ms`)은 `system.query_log`에서 질의 ID로 꺼냅니다.
- 방식 1의 `final` 질의는 `optimize_move_to_prewhere_if_final=0`(기본값)을 전제로 합니다. 이 설정이 켜지면 `status = 'PAID'` 조건이 FINAL 처리 전에 적용되어, 최신 버전이 REFUNDED인 주문의 이전 PAID 행이 남을 수 있습니다. `bench/env.sh` 출력에서 값을 확인합니다.
- 쿼리 캐시는 끄고(`use_query_cache=0`), `use_uncompressed_cache=0` 기본값을 그대로 둡니다. 5회 측정은 마크 캐시가 찬 상태이고, 마지막 1회는 `SYSTEM DROP MARK CACHE`와 `SYSTEM DROP UNCOMPRESSED CACHE` 뒤에 실행합니다. 운영체제 페이지 캐시는 비우지 않으므로 이 1회도 디스크에서 읽은 값은 아닙니다.

## 결과

원시 출력: [`results/test-2026-11-29.txt`](results/test-2026-11-29.txt)(테스트), [`results/test-2026-11-28.txt`](results/test-2026-11-28.txt)와 [`results/test-2026-11-26.txt`](results/test-2026-11-26.txt)(`latest_tuple`을 넣기 전 테스트, 같은 값), `results/bench-2026-11-29-run1.txt`에서 `run3.txt`(측정 세 회차, 아래 표의 값), `results/bench-2026-11-28-run1.txt`에서 `run3.txt`(`latest_tuple`을 넣기 전 측정), [`results/bench-2026-11-26.txt`](results/bench-2026-11-26.txt)(첫 측정), [`results/env-2026-11-26.txt`](results/env-2026-11-26.txt)(환경), [`results/final-split-merged-2026-11-26.txt`](results/final-split-merged-2026-11-26.txt)(FINAL 분할 확인)

### 정답과 각 방식의 합계(테스트로 단언)

주문 10,000건, 버전이 바뀐 주문 2,967건, CDC 행 15,986행. `GeneratedLoadTest`

| 방식 | 합계 | 정답과 비교 |
|---|---|---|
| 정답(Kotlin, 들어간 행만으로 계산) | 4,166,466.15 | |
| `final`, `argmax` | 4,166,466.15 | 같음 |
| `naive` | 6,999,531.98 | 틀림. 정답 + 대체된 PAID 행 금액 2,833,065.83 |
| `signed` | 4,166,466.15 | 같음 |
| `latest`, `latest_tuple` | 4,166,466.15 | 같음 |
| `refreshable`(갱신 직후) | 4,166,466.15 | 같음 |
| FINAL 없이 원본 합계, 병합 전 | 6,999,531.98 | 틀림(증분 뷰와 같은 값) |
| FINAL 없이 원본 합계, `OPTIMIZE FINAL` 뒤 | 4,166,466.15 | 같음(삭제 행이 없고 파티션이 하나인 이 데이터에서만) |
| `naive`, 원본 `OPTIMIZE FINAL` 뒤 | 6,999,531.98 | 여전히 틀림 |

### 전달 시나리오와 방식의 조합(테스트로 단언)

기대 결과는 `DeliveryMatrixTest`의 표 한 곳에 적혀 있고, 칸마다 테스트가 하나씩 만들어집니다. 정상 순서는 위와 같은 생성 데이터 1만 건이고, 나머지 셋은 대조 주문(PAID 30.00) 하나를 함께 넣은 손 계산 데이터입니다.

| 시나리오 | 넣은 행 | 정답 | `final` `argmax` | `naive` | `signed` | `latest` `latest_tuple` | `refreshable` |
|---|---|---|---|---|---|---|---|
| 정상 순서 | 생성 데이터, 버전 순서 | 4,166,466.15 | 맞음 | 틀림(6,999,531.98) | 맞음 | 맞음 | 맞음 |
| 같은 버전 중복 전달 | v1 PAID 100 한 번, v2 PAID 70 두 번 | 100.00 | 100.00 | 270.00 | 70.00 | 100.00 | 100.00 |
| 높은 버전 먼저 도착 | v2 REFUNDED 50 다음 v1 PAID 50 | 30.00 | 30.00 | 80.00 | 30.00 | 30.00 | 30.00 |
| 삭제 | v1 PAID 80, v2 `is_deleted = 1` | 30.00 | 30.00 | 110.00 | 30.00 | 30.00 | 30.00 |

- 네 시나리오 모두에서 `naive` 합계는 정답에 대체된 PAID 금액을 더한 값, 곧 들어간 PAID 행 전체의 합과 같았습니다.
- 중복 전달에서 `signed`가 틀린 이유: 취소 행과 새 행 묶음이 두 번 더해져 이전 금액 100이 두 번 빠지고 70이 두 번 더해집니다(30 + 100 - 100 + 70 - 100 + 70).
- 높은 버전이 먼저 도착해도 `FINAL`이 높은 버전(REFUNDED)을 남기는 것과, `ReplacingMergeTree(version, is_deleted)`의 `FINAL` 결과에 삭제된 주문이 나오지 않는 것도 단언합니다(`ReplacingMergeTreeSemanticsTest`).

### 갱신형 구체화 뷰의 지연(테스트로 단언)

주문 1,000건. 갱신 뒤 PAID 주문 하나에 REFUNDED 새 버전을 넣었습니다. `RefreshableTest`

| 시점 | 정답 | 갱신형 뷰 |
|---|---|---|
| 갱신 직후 | 402,869.13 | 402,869.13 |
| 환불 행을 넣은 뒤, 다음 갱신 전 | 402,049.26 | 402,869.13(이전 값) |
| `SYSTEM REFRESH VIEW` 뒤 | 402,049.26 | 402,049.26 |

`allow_experimental_refreshable_materialized_view`는 25.8에서 `is_obsolete = 1`이고 설명은 "Obsolete setting, does nothing."입니다. 테스트는 이 설정 없이 뷰를 만들고 `system.view_refreshes`에 등록되는 것을 확인합니다.

### 읽기 비용(측정, 주문 100만 건, CDC 1,598,633행)

모든 방식의 합계는 같은 값 414,668,311.42였고, `naive`만 696,749,792.64였습니다. 값은 질의마다 5회 실행한 중앙값이고, 2026-11-29에 같은 측정 순서를 세 번 반복해 세 회차의 범위를 적었습니다. read_rows, read_bytes는 세 회차가 모두 같았습니다.

병합 전(테이블마다 활성 파트 40개)

| 질의 | read_rows | read_bytes | memory | ms |
|---|---|---|---|---|
| `final` | 2,325,370 | 81.08 MiB | 56.89 MiB에서 61.78 MiB | 176에서 188 |
| `argmax` | 1,598,633 | 55.46 MiB | 545.24 MiB에서 547.06 MiB | 238에서 247 |
| `naive` | 120 | 1.88 KiB | 829.51 KiB에서 829.98 KiB | 7에서 9 |
| `signed` | 120 | 1.88 KiB | 812.15 KiB에서 830.58 KiB | 8에서 9 |
| `latest` | 1,598,633 | 329.31 MiB | 553.45 MiB에서 558.08 MiB | 288에서 300 |
| `latest_tuple` | 1,598,633 | 146.36 MiB | 513.55 MiB에서 520.83 MiB | 497에서 524 |
| `refreshable` | 30 | 480 B | 170.80 KiB에서 173.33 KiB | 4 |

`OPTIMIZE FINAL` 뒤(테이블마다 활성 파트 1개)

| 질의 | read_rows | read_bytes | memory | ms |
|---|---|---|---|---|
| `final` | 1,090,112 | 38.05 MiB | 40.11 MiB에서 42.77 MiB | 29에서 36 |
| `argmax` | 1,000,000 | 34.90 MiB | 246.34 MiB에서 252.38 MiB | 144에서 164 |
| `naive` | 30 | 480 B | 149.86 KiB에서 150.67 KiB | 3에서 4 |
| `signed` | 30 | 480 B | 150.84 KiB | 4 |
| `latest` | 1,000,000 | 205.99 MiB | 254.18 MiB에서 298.18 MiB | 200에서 226 |
| `latest_tuple` | 1,000,000 | 91.55 MiB | 295.73 MiB | 285에서 309 |
| `refreshable` | 30 | 480 B | 169.63 KiB에서 171.25 KiB | 4 |

- `final`의 read_rows가 테이블 행 수보다 많은 것은 FINAL을 여러 스레드로 나눠 읽을 때 주문 번호 범위 경계의 그래뉼을 양쪽에서 읽기 때문으로 봅니다. 병합 뒤 같은 질의를 `max_threads=1`로 실행하면 read_rows가 1,000,000이 되고, 실행 파이프라인에는 범위 분할 단계(`FilterSortedStreamByRange`)가 12개 있습니다(`./bench/final_split.sh`). 늘어난 90,112행은 8,192행 그래뉼 11개와 같습니다.
- `latest`는 `final`보다 읽은 행이 적지만(병합 전 1,598,633행 대 2,325,370행) 바이트는 더 많고 더 느렸습니다. read_bytes는 `final`의 4.06배(병합 전), 5.41배(병합 뒤)였고, 행 하나당으로 보면 두 상태 모두 약 5.9배입니다. 상태 컬럼(`AggregateFunction`)이 값과 version을 함께 담기 때문입니다.
- `latest_tuple`은 상태를 튜플 하나로 묶어 read_bytes가 `latest`의 절반 아래(병합 전 146.36 MiB 대 329.31 MiB, 병합 뒤 91.55 MiB 대 205.99 MiB)였지만, 시간은 `latest`보다 길었습니다(병합 전 497ms에서 524ms 대 288ms에서 300ms). 메모리는 병합 전에는 조금 적고 병합 뒤에는 비슷했습니다. 시간이 길어진 원인은 확인하지 않았습니다.
- `argmax`의 메모리는 `final`의 약 9배(병합 전), 약 6배(병합 뒤)였습니다. `argmax`는 주문 100만 개를 `GROUP BY order_id` 해시 테이블에 모두 올려야 하지만, `final`은 정렬 키 순서로 정렬된 파트를 합치며 흘려보내므로 주문별 상태를 오래 들고 있지 않기 때문으로 봅니다(소스 코드로는 확인하지 않았습니다).

### 적재 비용(측정, 병합을 멈춘 상태, INSERT 40회)

| 대상 | written_rows 합 | 시간 합(ms) | 최대 메모리 |
|---|---|---|---|
| `orders_plain`(뷰 없음, 같은 행) | 1,598,633 | 1,473에서 1,535 | 9.56 MiB에서 9.70 MiB |
| `orders_cdc`(뷰 `naive`, `latest`, `latest_tuple`) | 4,796,019 | 5,200에서 5,358 | 145.91 MiB에서 153.48 MiB |
| `orders_signed`(뷰 `signed`) | 2,197,386 | 3,408에서 3,557 | 15.65 MiB에서 19.65 MiB |

| 뷰 | 읽은 행 | 쓴 행 | 뷰 처리 시간 합(ms) | 대상 테이블 디스크(병합 전) |
|---|---|---|---|---|
| `mv_paid_daily_naive` | 1,598,633 | 120 | 115에서 122 | 13.26 KiB |
| `mv_order_latest` | 1,598,633 | 1,598,633 | 2,182에서 2,344 | 14.24 MiB |
| `mv_order_latest_tuple` | 1,598,633 | 1,598,633 | 3,300에서 3,416 | 15.32 MiB |
| `mv_paid_daily_signed` | 2,197,266 | 120 | 113에서 126 | 13.25 KiB |

- `orders_cdc`의 written_rows는 원본 1,598,633행에 뷰 세 개가 쓴 행(120 + 1,598,633 + 1,598,633)을 더한 값입니다. 2026-11-28 측정(뷰 두 개, 3,197,386행)과 비교하면 `latest_tuple` 뷰를 더한 만큼 늘었습니다.
- 두 최신 값 상태 뷰는 들어온 행 수만큼 상태 행을 썼습니다. 생성 데이터는 주문당 평균 약 1.6개 버전이고, 한 INSERT 묶음 안에서 같은 주문이 한 번만 나오므로 뷰의 `GROUP BY order_id`가 행을 줄이지 못합니다. 대상 테이블은 병합 전까지 원본과 같은 1,598,633행이었습니다.
- `mv_order_latest_tuple`의 뷰 처리 시간은 `mv_order_latest`의 약 1.5배였습니다.
- `orders_signed`는 취소 행 때문에 원본보다 598,633행(약 37%) 많습니다.
- 갱신형 뷰 1회 갱신: 병합 전 190ms에서 292ms(읽은 행 2,325,370), 병합 뒤 40ms에서 57ms(읽은 행 1,090,112). 회차마다 3번 갱신한 9회의 범위입니다(`./bench/refresh.sh`).

### 측정 환경

MacBookPro15,1, Intel Core i7-8850H, 메모리 16GB, macOS 15.7.9, Docker Desktop(엔진 28.3.2, CPU 12개, VM 메모리 7.65GiB), ClickHouse 25.8.33.6(`max_threads` 12, `mark_cache_size` 5GiB, `optimize_move_to_prewhere_if_final` 0, 그 밖의 설정은 이미지 기본값). README의 측정값은 2026-11-29에 `./bench/all.sh`로 세 번 반복한 것이고, 회차마다 1분 load average가 6 아래로 내려간 뒤 시작했습니다. 읽기 측정 중 1분 load average는 5.17에서 7.40 사이였습니다. 같은 장비에서 다른 작업이 함께 돌았으므로 시간 값은 크기 비교로만 읽어야 합니다. read_rows와 written_rows는 부하와 무관합니다.

이전 측정은 기록으로 남겨 두었습니다. 2026-11-28의 세 회차(load average 4.3에서 10.3)는 `latest_tuple`이 없던 때의 측정이고, 읽은 행과 쓴 행은 이번과 같았습니다. 2026-11-26의 첫 측정(load average 12에서 29)은 `results/bench-2026-11-26.txt`에 있고, 그때 `bench/env.sh`의 오류로 서버 설정(`mark_cache_size` 등) 줄이 빠져 있습니다. 같은 날 따로 뽑은 설정은 `results/env-2026-11-26.txt`에 있습니다.

## 해석과 한계

해석

- 증분 뷰 하나로 버전 행의 합계를 유지하는 방식(2)은 시험한 네 시나리오 모두에서 틀렸고, 오차는 대체된 PAID 금액과 같았습니다. 뷰 합계는 들어간 PAID 행 전체의 합이므로, 대체된 버전이 PAID가 아닌 데이터(예: 처음부터 최신 상태만 들어오거나, 이전 버전이 모두 PAID가 아닌 경우)에서는 맞습니다. 원본을 병합해도 뷰 대상 테이블은 바뀌지 않습니다. 오차의 원인이 병합 지연이 아니라 뷰가 블록 단위 트리거라는 데 있다는 뜻입니다.
- 취소 행 방식(3)은 입력 테이블에 원본보다 약 37% 많은 행을 쓰고 읽기는 날짜별 합계 몇 행이면 되지만, 같은 묶음의 재전달을 걸러 낼 장치가 없으면 틀립니다. 생산자가 이전 값을 알아야 한다는 전제도 따릅니다.
- 최신 값 상태 방식(4)은 두 형태 모두 정확했지만, 이 데이터에서는 상태 행이 줄지 않아 적재 때 원본만큼 더 쓰고 읽기도 `final`보다 오래 걸렸습니다. 튜플로 묶으면 읽는 바이트는 절반 아래로 줄었지만 읽기와 뷰 처리 시간은 늘었습니다. 이 결론은 주문당 평균 약 1.6개 버전이고 한 INSERT 묶음 안에 같은 주문이 한 번만 나오는 조건에서 나온 것입니다. 한 묶음 안에 같은 주문의 변경이 여러 번 들어오면 뷰의 `GROUP BY`가 행을 줄이므로 결과가 달라질 수 있습니다.
- 갱신형 뷰(5)는 읽기가 가장 가볍고 갱신 직후에는 정확하지만, 갱신 주기만큼 늦습니다. 갱신 한 번은 `final` 질의와 같은 행 수를 읽었습니다.
- 읽을 때 계산하는 방식(1)은 시험한 네 시나리오 모두에서 맞았습니다. 이 결과는 `optimize_move_to_prewhere_if_final=0`과, 같은 주문의 버전마다 version 값이 다르다는 전제 위에 있습니다. 비용은 파트 수에 따라 크게 달라졌습니다(`final` 176ms에서 188ms가 병합 뒤 29ms에서 36ms).

한계

- CDC 적재를 큰 INSERT 40회(평균 약 4만 행, 버전 1은 묶음당 10만 행)로 흉내 냈습니다. 실제 CDC는 더 작은 INSERT를 더 자주 넣으므로 파트 수와 뷰 호출 횟수가 다릅니다.
- 측정한 병합 상태는 두 극단(테이블마다 활성 파트 40개, 1개)뿐입니다. 병합 전 상태는 `SYSTEM STOP MERGES`로 만든 것이고, 실제 운영에서는 백그라운드 병합이 그 사이 어딘가에 있습니다.
- `version`은 1부터 빈틈없이 늘어나는 정수입니다. 실제 CDC의 버전(로그 위치 등)은 큰 수이고 주문마다 연속하지 않습니다. 판정에는 대소 관계만 쓰므로 방식별 결과는 같다고 봅니다. 다만 `sql/03_load.sql`의 취소 행 적재는 직전 버전을 `version - 1`로 찾으므로 이 가정이 필요합니다(`CancelRowProducer`는 필요하지 않습니다).
- 같은 주문에 version이 같은 행이 둘 들어오고 값이 다르면, 컬럼마다 `argMax`를 따로 쓰는 `latest`와 `argmax`는 컬럼마다 다른 행의 값을 골라 섞을 수 있습니다. `latest_tuple`은 튜플 하나를 고르므로 섞이지 않습니다. `FINAL`은 이 경우 나중에 들어간 행을 남깁니다. 이 경우는 테스트하지 않았고, `GroundTruth`는 이런 입력에서 정답을 정할 수 없다며 실패합니다.
- 측정은 전체 합계 하나만 읽습니다. 주문 번호나 날짜로 범위를 좁히는 질의, 여러 컬럼으로 묶는 질의에서는 방식별 비용 순서가 달라질 수 있습니다.
- 최신 값 상태 방식(4)은 `order_id`로 묶은 상태 두 가지(컬럼별, 튜플)만 시험했습니다. 상태를 다르게 잡는 설계에서는 비용이 다를 수 있습니다.
- 중복 전달에서 증분 뷰와 취소 행 방식이 틀린 결과는 복제되지 않는 MergeTree 테이블에서 INSERT 중복 제거(`non_replicated_deduplication_window`, 기본값 0)를 켜지 않은 경우입니다. Replicated 테이블은 같은 내용의 블록을 다시 넣을 때만 중복으로 걸러 내며, 이 경우는 측정하지 않았습니다. 재시도에서 묶음 경계가 달라지면 같은 블록이 아니므로 걸러지지 않는다고 보지만, 이것도 확인하지 않았습니다.
- `final`의 read_rows가 테이블 행 수보다 많은 이유는 실행 파이프라인과 `max_threads=1` 비교에서 추론한 것이고, 소스 코드로는 확인하지 않았습니다.
- 1만 건 테스트에서 단언한 "증분 뷰 합계 = 정답 + 대체된 PAID 행 금액" 관계를 100만 건에서는 따로 계산하지 않았습니다.
- 취소 행을 보낸다는 설명이 없음을 ClickPipes의 Postgres CDC 문서에서 확인했고, MySQL CDC 문서에서는 같은 내용을 찾지 못했습니다.

## 구조

`src/main`은 실행 진입점이 없는 실험 하네스입니다. 테스트 코드와 나눠 둔 것은 경계를 컴파일러가 확인하게 하려는 것입니다. Testcontainers와 clickhouse-jdbc는 테스트 의존성이라 `src/main`에서 컴파일되지 않습니다. `java.sql`은 JDK에 있으므로, `domain`이 JDBC를 쓰지 않는다는 것은 컴파일러가 아니라 `import` 규칙으로 지킵니다.

- `sql/`: 테이블과 뷰 정의, 데이터 생성, 버전별 적재, 방식별 읽기 질의. 테스트와 측정 스크립트가 같은 파일을 읽습니다.
- `src/main/kotlin/io/github/iohyeon/cdcmv/domain/`: CDC 행(`OrderVersion`), 정답 계산(`GroundTruth`), 취소 행 생산자 규칙(`CancelRowProducer`). 데이터베이스를 모릅니다.
- `src/main/kotlin/io/github/iohyeon/cdcmv/strategy/`: 집계 방식 계약(`AggregationStrategy`)과 다섯 방식의 질의 일곱 개 선언. SQL은 질의 이름으로만 가리킵니다.
- `src/main/kotlin/io/github/iohyeon/cdcmv/scenario/`: 전달 시나리오 네 가지를 데이터로 표현합니다.
- `src/main/kotlin/io/github/iohyeon/cdcmv/infra/`: JDBC 래퍼, SQL 파일 읽기, 실험 데이터베이스 생성과 합계 읽기, CDC 전달 재현.
- `src/test/kotlin/io/github/iohyeon/cdcmv/{domain,strategy,scenario,infra}/`: 데이터베이스 없이 도는 단위 테스트.
- `src/test/kotlin/io/github/iohyeon/cdcmv/integration/`: 컨테이너를 쓰는 통합 테스트와 조합 표 테스트.
- `src/test/kotlin/io/github/iohyeon/cdcmv/support/`: 통합 테스트가 함께 쓰는 ClickHouse 컨테이너.
- `bench/`: 측정 스크립트, 공통 설정(`common.sh`), 전체 순서 실행(`all.sh`).
- `results/`: README 숫자의 원시 출력.

## 참고 문서

- [ClickHouse, ReplacingMergeTree](https://clickhouse.com/docs/engines/table-engines/mergetree-family/replacingmergetree)
- [ClickHouse, VersionedCollapsingMergeTree](https://clickhouse.com/docs/engines/table-engines/mergetree-family/versionedcollapsingmergetree)
- [ClickHouse, Incremental materialized view](https://clickhouse.com/docs/materialized-view/incremental-materialized-view)
- [ClickHouse, Refreshable materialized view](https://clickhouse.com/docs/materialized-view/refreshable-materialized-view)
- [ClickHouse, CREATE VIEW](https://clickhouse.com/docs/sql-reference/statements/create/view)
- [ClickPipes for Postgres, Deduplication strategies](https://clickhouse.com/docs/integrations/clickpipes/postgres/deduplication)
