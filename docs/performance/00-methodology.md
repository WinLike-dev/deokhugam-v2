# 성능 측정 기준 및 실행 방법

## 목적

v2.0 고도화 각 단계(캐시, 동시성 제어, 배치, 비동기 메시징, 전문 검색)는 도입 전에 동일한 시드 데이터와 k6 시나리오로 v1.0 기준 수치를 먼저 측정하고, 도입 후 동일 조건으로 재측정해 개선 효과를 비교한다.

## 측정 환경 구성

```sh
# 1. PostgreSQL + v2 로컬 인프라 기동
cp -n .env.example .env
docker compose -f compose.yaml up -d --wait

# 2. 로컬 Prometheus(9090) + Grafana(3000) 기동
docker compose -f monitoring/compose.local.yaml up -d

# 3. 애플리케이션 기동 (Flyway V1 적용 및 /actuator/prometheus 노출)
./gradlew bootRun
```

- Prometheus: `http://localhost:9090/targets` (`deokhugam-local` UP 확인)
- Grafana: `http://localhost:3000` (`admin` / `admin`, `Deokhugam - Baseline` 대시보드 자동 프로비저닝)

## 시드 데이터 규모

`./perf/seed/run-seed.sh [smoke|medium|large]`로 적재하며, 실행 완료 시 `perf/seed/targets.json`에 핫 도서/리뷰/사용자 ID와 검색 키워드가 함께 생성된다.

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

## 스모크 검증

```sh
./perf/seed/run-seed.sh smoke
k6 run perf/k6/00-smoke.js
./perf/scripts/collect-metrics.sh smoke
```
