# 성능 측정 기준 및 실행 방법

## 목적

v2.0 고도화 각 단계(캐시, 동시성 제어, 배치, 비동기 메시징, 전문 검색)는 도입 전에 동일한 시드 데이터와 k6 시나리오로 v1.0 기준 수치를 먼저 측정하고, 도입 후 동일 조건으로 재측정해 개선 효과를 비교한다.

## 측정 환경 구성

```sh
# 1. PostgreSQL + v2 로컬 인프라(Redis · Kafka · Elasticsearch) 기동
cp -n .env.example .env
docker compose -f compose.yaml -f compose.v2.yaml up -d --build --wait

# 2. 로컬 Prometheus(9090) + Grafana(3000) 기동
docker compose -f monitoring/compose.local.yaml up -d

# 3. 애플리케이션 기동 (Flyway V1~V8 적용 및 /actuator/prometheus 노출)
./gradlew bootRun
```

- Prometheus는 `http://localhost:9090/targets`에서 수집 상태를 확인한다. Docker의 호스트 게이트웨이에서 루프백 주소에 접근할 수 없는 환경에서는 호스트에서 Prometheus를 실행해 `127.0.0.1:8080`을 수집 대상으로 지정하거나, 아래 스크립트로 앱 엔드포인트를 직접 수집한다.
- Grafana: `http://localhost:3000` (`admin` / `admin`, `Deokhugam - Baseline`과 `Deokhugam v2 - Observability Overview` 대시보드 자동 프로비저닝)

## 시드 데이터 규모

Flyway 적용이 끝나면 앱을 종료하고 `./perf/seed/run-seed.sh [smoke|medium|large]`로 적재한다. 실행 완료 시 `perf/seed/targets.json`에 핫 도서·리뷰·사용자 ID와 검색 키워드가 생성된다. 적재 후 앱을 다시 기동한다.

| 프로파일 | users (탈퇴 포함) | books | reviews | review_likes | comments | 용도 |
| :--- | ---: | ---: | ---: | ---: | ---: | :--- |
| `smoke` | 100 (20) | 100 | 300 | 600 | 300 | 파이프라인 동작 확인 |
| `medium` | 10,000 (500) | 10,000 | 50,000 | 100,000 | 50,000 | 빠른 반복 계측 |
| `large` | 50,000 (1,000) | 50,000 | 200,000 | 400,000 | 200,000 | 본 측정 리포트 기준 |

## 수집 지표 (4계층)

1. **k6 클라이언트**: `http_reqs`(RPS), `http_req_failed`(에러율), `checks`(정합성), `http_req_duration`(`avg`, `p50`, `p95`, `p99`, `max`)
2. **JVM / Tomcat / HikariCP**: `hikaricp_connections_active`, `hikaricp_connections_pending`, `hikaricp_connections_acquire_seconds`, `hikaricp_connections_timeout_total`, `tomcat_threads_busy_threads`, `jvm_memory_used_bytes{area="heap"}`, `jvm_gc_pause_seconds_*`, `process_cpu_usage`
3. **커스텀 Micrometer (`deokhugam.*`)**: 단계별로 추가되는 인증, 캐시, 분산 락, 배치, Outbox/Kafka, 검색·Circuit Breaker 지표
4. **DB / 인프라 내부**: PostgreSQL `EXPLAIN (ANALYZE, BUFFERS)`, 정합성 검증 SQL, Redis `INFO stats`, Kafka Consumer Lag / `.DLT`, Elasticsearch `_analyze`·`took`

## 단계별 리포트

| 단계 | 리포트 | 내용 |
| :--- | :--- | :--- |
| 01 | [인증·인가 전환 기록](01-auth-security-audit.md) | v1.0 취약점 재현 → Spring Security + JWT + Redis RTR/RBAC |
| 02 | [대시보드·도서 읽기 캐시 측정](02-redis-cache-and-stampede.md) | Redis Look-Aside 캐시와 스탬피드 방어 Before/After |
| 03 | [리뷰 작성·좋아요 동시성 제어 전략 비교](03-concurrency-lock-comparison.md) | 낙관적 재시도·비관적 락·Redisson 3종 비교 |
| 04 | [Spring Batch Chunk 전환과 재실행](04-spring-batch-chunk-and-restart.md) | 청크·Keyset Paging·중간 실패 재시작 |
| 05 | [Transactional Outbox + Kafka 기반 이벤트 전달](05-outbox-kafka-eda.md) | 동기 리스너 결합 제거, 멱등 Consumer·DLQ |
| 06 | [Elasticsearch + Nori 검색 어댑터](06-elasticsearch-nori-search.md) | QueryDSL ILIKE → ES+Nori, 재색인·장애 Fallback |

## k6 시나리오

| 스크립트 | 용도 | 실행 스크립트 |
| :--- | :--- | :--- |
| [`00-smoke.js`](../../perf/k6/00-smoke.js) | 시드·API·모니터링 연결 확인 | `k6 run perf/k6/00-smoke.js` |
| [`01-dashboard-book-read.js`](../../perf/k6/01-dashboard-book-read.js) | 대시보드·도서 상세 읽기 부하 | `LABEL=mid k6 run perf/k6/01-dashboard-book-read.js`, `run-cache-stampede.sh` |
| [`02-review-write-and-like-contention.js`](../../perf/k6/02-review-write-and-like-contention.js) | 같은 도서 리뷰 작성·핫 리뷰 좋아요 경합 | `run-lock-contention.sh` |
| [`03-write-event-coupling.js`](../../perf/k6/03-write-event-coupling.js) | 좋아요·댓글 쓰기 이벤트 결합과 Lost Update | `run-event-coupling.sh` |
| [`04-book-review-search.js`](../../perf/k6/04-book-review-search.js) | 도서·리뷰 검색 부하 | `run-search-benchmark.sh` |

## 스모크 검증

`smoke` 시드 적재 후 재기동한 앱에서 실행한다.

```sh
k6 run perf/k6/00-smoke.js
./perf/scripts/collect-metrics.sh smoke
```
