# 덕후감 v2.0 (백엔드 단독 고도화)

## 1. 프로젝트 개요

이 저장소는 Codeit SB14 4인 팀 프로젝트였던 **덕후감 v1.0**([원본 팀 레포](https://github.com/sb14-Odeok/sb14-deokhugam-Odeok))의 히스토리를 보존한 상태에서, 백엔드 아키텍처와 성능을 단독으로 고도화한 **v2.0 저장소**([`WinLike-dev/deokhugam-v2`](https://github.com/WinLike-dev/deokhugam-v2))입니다. 팀 프로젝트 종료 지점은 Annotated Tag [`v1.0-team`](https://github.com/WinLike-dev/deokhugam-v2/tree/v1.0-team)으로 고정되어 있습니다.

v2.0에서는 v1.0이 함께 제공하던 번들 SPA를 제거하고 **무상태 REST API 서버**로 전환했습니다. 인증·캐시·동시성·배치·이벤트 전달·검색의 핵심 기술은 모두 다음 순서로 검증했습니다.

1. 로컬 대량 시드(`large`: 사용자 50,000(탈퇴 1,000 포함), 도서 50,000, 리뷰 200,000, 좋아요 400,000, 댓글 200,000) 적재
2. k6 부하와 JVM·HikariCP·PostgreSQL·Redis·Kafka·Elasticsearch 프로파일링으로 Before 실측
3. 기능 구현
4. 동일 조건에서 After 재측정 및 정합성 SQL 검증

측정 환경과 재현 절차는 [성능 측정 기준](docs/performance/00-methodology.md)에 정리되어 있습니다. 단계별 판단 근거와 남은 한계는 각 성능 리포트에 함께 기록했습니다.

## 2. v2.0 아키텍처 및 기술 스택

| 영역 | 구성 |
| :--- | :--- |
| Runtime | Java 21, Spring Boot 4.1.1, Gradle |
| Persistence | PostgreSQL 15, Spring Data JPA, QueryDSL 7.7, Flyway `V1`~`V8`, `ddl-auto: validate` |
| Auth | Spring Security 7, Nimbus HS256 JWT(Access 15분·Refresh 7일), Redis RTR·Access Blacklist, OAuth2 Google/Kakao |
| Cache | Redis Look-Aside, 캐시별 TTL·jitter, 분산 락 기반 Stampede 방어 |
| Concurrency | Redisson, `LockTemplate` 기반 `optimistic-retry` / `pessimistic` / `redisson` 전략 |
| Batch | Spring Batch 6 Chunk, Keyset Paging, Alias Swap 재색인, `JobRepository` 메타데이터 기반 재시작 |
| Event | Transactional Outbox(`FOR UPDATE SKIP LOCKED`), Kafka KRaft 3.9, 멱등 Consumer(`processed_events`), `.DLT` |
| Search | Elasticsearch 8.17.4 + Nori, Resilience4j `esSearch` Circuit Breaker, QueryDSL Fallback |
| Observability | Micrometer, Prometheus, Grafana, `/actuator/prometheus` |
| Test / Load | JUnit 5, Testcontainers(PostgreSQL·Redis·Kafka·Elasticsearch), k6 |

요청 처리 흐름은 도메인별 `domain → application → adapter` 계층으로 나뉩니다. 쓰기 트랜잭션에서 발생한 이벤트는 Outbox에 함께 적재되고, 릴레이가 Kafka로 발행합니다. 검색은 `SearchExecutor`가 `app.search.engine` 설정에 따라 Elasticsearch와 QueryDSL을 라우팅하며, Elasticsearch 장애 시 Circuit Breaker와 Fallback으로 QueryDSL 경로를 사용합니다.

## 3. 정량 성능·안정성 개선 요약

아래 수치는 `docs/performance/01`~`06`에 기록된 실측값을 그대로 인용했습니다. 측정 조건과 표본 한계는 각 리포트를 참고하세요.

| 단계 | 핵심 Before → After | 리포트 |
| :--- | :--- | :--- |
| 인증·인가 | v1.0 무인증·헤더 위조로 가능하던 재현 시나리오 6건 → `401`/`403` 차단, 로그아웃·탈퇴·Refresh 재사용 즉시 무효화 | [01](docs/performance/01-auth-security-audit.md) |
| 캐시 정상 부하 | No Cache → 스탬피드 방어(기본값) RPS 395.27 → 11,538.60, p95 668.70ms → 41.73ms | [02](docs/performance/02-redis-cache-and-stampede.md) |
| 캐시 동시 만료 | DB load 1,304 → 160(-87.7%), Hikari pending 135 → 0, 최악 1초 구간 p99 1,577.35ms → 390.79ms | [02](docs/performance/02-redis-cache-and-stampede.md) |
| 동시 리뷰 작성 | 같은 도서 50건 중 2xx 6건 → 50건(pessimistic p95 348.67ms) | [03](docs/performance/03-concurrency-lock-comparison.md) |
| 핫 리뷰 좋아요 | 2xx 0%, 5xx 90건 → Redisson 2xx 100%, 301.60 RPS, p99 651.29ms | [03](docs/performance/03-concurrency-lock-comparison.md) |
| 파워 유저 조회 | 목록 쿼리 22.021ms → 0.049ms(Index Scan), shared hit 9,806 → 24 | [03](docs/performance/03-concurrency-lock-comparison.md) |
| 인기 도서 배치 | 4개 기간 합계 1,093.5ms → 666.9ms, 기간별 힙 증가 13~330MB → 1~2MB(`-Xmx1g`) | [04](docs/performance/04-spring-batch-chunk-and-restart.md) |
| 파워 유저 마감 배치 | 52,645.8ms → 3,571.7ms(14.7배), 트랜잭션 49,005 → 119건 | [04](docs/performance/04-spring-batch-chunk-and-restart.md) |
| 탈퇴 회원 정리 배치 | 1회 실행 삭제 20건(잔여 980) → 1,000건(잔여 0) | [04](docs/performance/04-spring-batch-chunk-and-restart.md) |
| 쓰기 이벤트 결합 | RPS 4.33 → 1,179.34, p99 5,158.44ms → 414.78ms, 2xx 0/130 → 23,683/23,683 | [05](docs/performance/05-outbox-kafka-eda.md) |
| Lost Update | 댓글 유실률 75.00% → 0.00%, 커밋 댓글 20건 → 100건 | [05](docs/performance/05-outbox-kafka-eda.md) |
| 브로커 중단 복구 | Kafka 중지 중 쓰기 10/10 성공, `PENDING` 40건 적재 후 재기동 4초 만에 `PUBLISHED` 40건 | [05](docs/performance/05-outbox-kafka-eda.md) |
| 검색 부하 | RPS 9.88 → 1,817.36(183.9배), p99 22,907.74ms → 131.52ms, zero-hit 49% → 0% | [06](docs/performance/06-elasticsearch-nori-search.md) |
| 검색 DB 부하 | Hikari pending 190 → 0, `tup_returned` +154,045,597 → +51,957(-99.97%) | [06](docs/performance/06-elasticsearch-nori-search.md) |
| 재색인 | 도서 50,000건 9.64s, 리뷰 200,000건 24.74s, Alias 원자적 스왑 | [06](docs/performance/06-elasticsearch-nori-search.md) |
| 검색 장애 Fallback | 30 VU 중단 구간 5xx 0건, QueryDSL Fallback 254건, ES 재기동 후 자동 복구 | [06](docs/performance/06-elasticsearch-nori-search.md) |

인기 리뷰 배치 4개 기간 합계(1,247.0ms → 1,251.3ms), 탈퇴 회원 정리(314.2ms → 2,066.9ms), 만료 알림 정리(29.8ms → 198.2ms)는 처리 범위·복구 가능성을 얻는 대신 실행 시간이 같거나 늘어난 항목입니다. 각 리포트의 "남은 문제"에 비용과 한계를 함께 적었습니다.

## 4. 단계별 고도화 구성 및 롤백 스위치

### PR #1 ~ #14

| PR | 범위 |
| :--- | :--- |
| #1 | Flyway 마이그레이션과 Testcontainers 기반 통합 테스트 기반 구성 |
| #2 | 로컬 Prometheus·Grafana·k6 베이스라인 측정 환경 |
| #3 | Spring Security 7 + Nimbus HS256 JWT 인증 전환, v1.0 헤더 인증 제거 |
| #4 | Redis RTR·Refresh 재사용 탐지·Access Blacklist, `USER`/`ADMIN` RBAC |
| #5 | Google·Kakao OAuth2 소셜 로그인과 일회성 코드 교환 |
| #6 | Redis Look-Aside 캐시와 동시 만료 Stampede 방어 |
| #7 | 낙관적 재시도·비관적 락·Redisson 비교 및 `LockTemplate` 전략화 |
| #8 | 인기 도서·인기 리뷰 Spring Batch 6 Chunk 전환과 메타데이터 재실행 |
| #9 | 파워 유저 마감·탈퇴 회원 정리·만료 알림 정리 Keyset Paging 배치 |
| #10 | Transactional Outbox 테이블·릴레이·Kafka Producer |
| #11 | 멱등 Consumer, Retry/`.DLT`, 5종 이벤트 전환, Outbox 파이프라이닝 |
| #12 | Elasticsearch + Nori 검색 어댑터와 Circuit Breaker Fallback |
| #13 | Kafka 증분 동기화, 무중단 Alias Swap 재색인, 기본 검색 엔진 전환 |
| #14 | Grafana v2 통합 대시보드, 성능 리포트 정합성 점검, README 정리 |

### Flyway 마이그레이션

| 버전 | 내용 |
| :--- | :--- |
| `V1__init_v1_schema.sql` | v1.0 기본 스키마 |
| `V2__add_user_role.sql` | `users.role`(`USER`/`ADMIN`) 추가 |
| `V3__oauth2_social_accounts.sql` | OAuth2 소셜 계정 연동 테이블 |
| `V4__add_review_active_unique_and_user_score_indexes.sql` | 활성 리뷰 부분 유니크 인덱스, 리뷰 버전, 파워 유저 정렬 인덱스 |
| `V5__init_spring_batch_metadata.sql` | Spring Batch 6.0.5 `JobRepository` 메타데이터 |
| `V6__create_outbox_events.sql` | `outbox_events` 테이블과 부분 인덱스 |
| `V7__create_processed_events.sql` | `processed_events`, `dead_letter_events`, 인기 도서 FK 교체 (Flyway 콜백에서 기존 FK 이름 정규화) |
| `V8__cascade_notification_review_fk.sql` | 리뷰 삭제 시 알림 자동 삭제 FK |

### 런타임 Feature Switch

| 환경변수 | 기본값 | 전환 효과 |
| :--- | :--- | :--- |
| `OAUTH2_ENABLED` | `false` | `false`면 공급자 키 없이 기동하고 소셜 로그인을 비활성화 |
| `CACHE_ENABLED` | `true` | `false`면 캐시를 우회해 v1.0 No Cache 경로로 동작 |
| `CACHE_STAMPEDE_PROTECTION` | `true` | `false`면 단순 TTL 캐시로 동작 |
| `LOCK_BOOK_RATING_STRATEGY` | `pessimistic` | `optimistic-retry` / `pessimistic` / `redisson` 선택 |
| `LOCK_REVIEW_LIKE_STRATEGY` | `redisson` | `optimistic-retry` / `pessimistic` / `redisson` 선택 |
| `BATCH_V2_ENABLED` | `true` | `false`면 순위 스케줄러를 v1.0 경로로 실행 |
| `EVENTS_DELIVERY_MODE` | `outbox-kafka` | `in-process`면 기존 동기 `@TransactionalEventListener` 경로로 롤백 |
| `SEARCH_ENGINE` | `elasticsearch` | `querydsl`이면 Elasticsearch를 거치지 않고 즉시 기존 검색으로 전환 |
| `SEARCH_FALLBACK_ENABLED` | `true` | `false`면 Elasticsearch 실패 시 QueryDSL 대체 없이 예외를 전파 |

## 5. 패키지 구조

```text
src/main/java/com/sprint/deokhugam/
├── auth/                # JWT, Redis RTR/Blacklist, OAuth2
│   ├── domain/
│   ├── application/
│   └── adapter/
├── book/                # 도서, ISBN, S3 썸네일, 검색 포트
├── comment/             # 리뷰 댓글
├── dashboard/           # 인기 도서·인기 리뷰
│   ├── book/
│   └── review/
├── notification/        # 댓글·좋아요·순위 알림
├── review/              # 리뷰, 좋아요, 검색
├── user/                # 회원, 파워 유저, 탈퇴 정리
└── common/
    ├── batch/           # Spring Batch 잡·리스너·메트릭
    ├── cache/           # Redis Look-Aside, Stampede 방어
    ├── config/          # JPA, QueryDSL, Redisson, 스케줄링, Swagger 설정
    ├── entity/          # 공통 엔티티
    ├── exception/       # 공통 예외·에러 코드
    ├── lock/            # LockTemplate, 전략별 락
    ├── outbox/          # Outbox 릴레이·멱등 Consumer·DLQ
    ├── pagination/      # 커서 페이지네이션
    ├── ranking/         # 기간·순위 공통 모델
    ├── search/          # Elasticsearch 인덱스·커서·Circuit Breaker
    └── web/             # MDC 로깅 필터
```

각 도메인은 `domain`(엔티티·도메인 규칙), `application`(유스케이스·포트), `adapter`(API·영속성·외부 연동)로 나뉩니다.

## 6. 로컬 실행 및 성능 측정 재현

### 6.1 인프라 기동

Java 21, Docker Compose, `jq`가 필요합니다. 성능 시나리오를 실행하려면 k6도 설치합니다.

```sh
cp -n .env.example .env
docker compose -f compose.yaml -f compose.v2.yaml up -d --build --wait
docker compose -f monitoring/compose.local.yaml up -d
```

- PostgreSQL 15: `127.0.0.1:5432`
- Redis 7: `127.0.0.1:6379`
- Kafka KRaft 3.9: `127.0.0.1:9092`
- Kafka UI: `http://localhost:8085`
- Elasticsearch 8.17.4 + Nori(검색 전용): `127.0.0.1:9201`
- Prometheus: `http://localhost:9090`
- Grafana: `http://localhost:3000` (`admin` / `admin`)

### 6.2 Flyway 선행 기동과 시드 적재

```sh
# 1) 앱을 한 번 기동해 Flyway V1~V8을 적용한다
./gradlew bootRun
# 앱이 기동되고 Flyway 적용이 끝나면 Ctrl+C로 종료한다

# 2) 시드를 적재한다. seed.sql이 users를 초기화하므로 첫 기동에서 만든 로컬 admin은 사라진다
./perf/seed/run-seed.sh large

# 3) 앱을 다시 기동해 로컬 admin 계정을 재생성한다
./gradlew bootRun
```

`large` 프로파일은 사용자 50,000(탈퇴 1,000 포함), 도서 50,000, 리뷰 200,000, 좋아요 400,000, 댓글 200,000을 적재합니다. 완료 시 k6가 재사용할 핫 도서·리뷰·사용자 ID와 검색 키워드가 `perf/seed/targets.json`에 생성됩니다.

### 6.3 애플리케이션 기동과 초기 색인

재기동한 `dev` 프로필은 `.env`를 읽고 `.env`의 `ADMIN_EMAIL`/`ADMIN_PASSWORD`로 로컬 관리자 계정을 다시 생성합니다. 초기 Elasticsearch 색인은 이 계정의 Access Token으로 아래 잡을 순서대로 한 번 실행합니다.

```sh
. ./.env
ADMIN_TOKEN=$(jq -n --arg email "$ADMIN_EMAIL" --arg password "$ADMIN_PASSWORD" \
  '{email: $email, password: $password}' | \
  curl -fsS -H "Content-Type: application/json" -d @- \
    "http://localhost:8080/api/auth/login" | jq -er .accessToken)
curl -fsS -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
  "http://localhost:8080/api/admin/batches/bookReindexJob/run" | jq -e '.[0] | select(.status == "COMPLETED")'
curl -fsS -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
  "http://localhost:8080/api/admin/batches/reviewReindexJob/run" | jq -e '.[0] | select(.status == "COMPLETED")'
```

두 잡의 응답에서 `status`가 `COMPLETED`인지 확인합니다. 이후 도서·리뷰 변경은 Outbox → Kafka → Elasticsearch 증분 동기화로 반영됩니다.

### 6.4 k6 재현

| 목적 | 명령 |
| :--- | :--- |
| 스모크 | `k6 run perf/k6/00-smoke.js` |
| 대시보드·도서 읽기 | `LABEL=mid k6 run perf/k6/01-dashboard-book-read.js` |
| 캐시 동시 만료 | `./perf/scripts/run-cache-stampede.sh` |
| 리뷰 작성·좋아요 경합 | `./perf/scripts/prepare-lock-contention.sh` 후 `./perf/scripts/run-lock-contention.sh <label>` |
| 쓰기 이벤트 결합 | `./perf/scripts/prepare-event-coupling.sh` 후 `./perf/scripts/run-event-coupling.sh <label>` |
| 도서·리뷰 검색 | `./perf/scripts/run-search-benchmark.sh <label>` |

k6 원본 시나리오는 `perf/k6/01-dashboard-book-read.js`, `02-review-write-and-like-contention.js`, `03-write-event-coupling.js`, `04-book-review-search.js`에 있습니다. 측정 산출물은 `perf/results/`에 남습니다.

Grafana에서는 `Deokhugam - Baseline`(HTTP/HikariCP/JVM)과 `Deokhugam v2 - Observability Overview`(`uid: deokhugam-v2`) 대시보드를 사용할 수 있습니다. v2 대시보드는 HTTP·HikariCP·JVM, 인증·Redis 캐시, 락·Spring Batch, Outbox·Kafka·DLQ, Elasticsearch·Nori·Circuit Breaker를 한 화면에 배치합니다.

### 6.5 빌드·포맷·테스트

```sh
./gradlew spotlessApply assemble spotlessCheck test
```

테스트는 Testcontainers로 PostgreSQL·Redis·Kafka·Elasticsearch(8.17.4 + Nori)를 자동 기동합니다. Docker가 실행 중이어야 합니다.

## 참고 문서

- [성능 측정 기준 및 실행 방법](docs/performance/00-methodology.md)
- [인증·인가 전환 기록](docs/performance/01-auth-security-audit.md)
- [대시보드·도서 읽기 캐시 측정](docs/performance/02-redis-cache-and-stampede.md)
- [리뷰 작성·좋아요 동시성 제어 전략 비교](docs/performance/03-concurrency-lock-comparison.md)
- [Spring Batch Chunk 전환과 재실행](docs/performance/04-spring-batch-chunk-and-restart.md)
- [Transactional Outbox + Kafka 기반 이벤트 전달](docs/performance/05-outbox-kafka-eda.md)
- [Elasticsearch + Nori 검색 어댑터](docs/performance/06-elasticsearch-nori-search.md)
