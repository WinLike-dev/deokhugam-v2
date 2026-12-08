# 리뷰 작성·좋아요 동시성 제어 전략 비교

## 측정 조건

2026-12-08 KST, Apple M2 macOS 26.5.1에서 Java 21.0.13.1, k6 2.4.0, PostgreSQL 15.20, Redis 7.4.12를 사용했다. 앱과 k6는 호스트에서, PostgreSQL과 Redis는 Docker에서 실행했다. HikariCP 풀은 기본값(최대 10), Tomcat 스레드는 기본값(최대 200)이다. 시드는 [대시보드·도서 읽기 캐시 측정](02-redis-cache-and-stampede.md)과 같은 `large`(사용자 50,000, 도서 50,000, 리뷰 200,000, 좋아요 400,000)를 사용했다.

Before는 이 변경 전 `3300972`의 앱(V3 스키마)으로 1회 측정했다. After는 같은 JAR을 전략별 환경변수로 재시작해 각 3회 측정했다. 실행마다 대상 도서·리뷰·사용자 상태를 측정 전 값으로 되돌렸다.

| 대상 | 선택 기준 | 측정 전 값 |
| --- | --- | ---: |
| 도서 | 활성 리뷰 수가 가장 많은 도서 | review_count 403, rating_sum 1,612 |
| 리뷰 | 좋아요 수가 가장 많은 리뷰 | like_count 1,001 |
| 작성 사용자 51명 | 대상 도서에 리뷰가 없는 활성 사용자 | - |
| 좋아요 사용자 100명 | 대상 리뷰에 좋아요 이력이 없는 활성 사용자 | - |

`perf/k6/02-review-write-and-like-contention.js`는 사용자마다 다른 Access 토큰으로 요청한다. 각 모드는 GET 10 VU 5초 워밍업 뒤에 시작한다.

| 시나리오 | 부하 |
| --- | --- |
| `review_same_book` | 서로 다른 50명이 같은 도서에 `POST /api/reviews`를 같은 시각에 1회씩 |
| `review_duplicate` | 같은 사용자 1명이 같은 도서에 `POST /api/reviews`를 같은 시각에 10회 |
| `like_hot_review` | 100 VU가 각자 다른 사용자로 같은 리뷰에 `POST /api/reviews/{id}/like`를 25초간 반복 |

## Before

| 시나리오 | 요청 | 2xx | 409 `REVIEW_ALREADY_EXISTS` | 409 `COMMON_CONFLICT` | 5xx | p95 (ms) | 최대 (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `review_same_book` | 50 | 6 | 0 | 44 | 0 | 205.25 | 209.82 |
| `review_duplicate` | 10 | 1 | 0 | 9 | 0 | 45.90 | 45.91 |
| `like_hot_review` | 90 | 0 | 0 | 0 | 90 | 30,160.73 | 30,171.96 |

- 같은 도서 동시 작성 50건 중 44건(88%)이 `Book.@Version` 충돌로 409를 받았다. 재시도가 없어 저장은 6건이다. 집계 오차는 0이었다.
- 같은 사용자 10회 동시 작성에서 활성 리뷰는 1건만 남았다. 중복 검사(`existsActiveReview`)는 경쟁을 막지 못하지만, 같은 트랜잭션의 도서 버전 갱신이 실패하면서 나머지 9건이 함께 롤백됐다. 9건 모두 "이미 작성한 리뷰"가 아닌 `COMMON_CONFLICT`로 응답했다.
- 좋아요는 완료된 90건이 모두 약 30초 뒤 500으로 끝났고 2xx는 0건이었다. 리뷰 행 락(`PESSIMISTIC_WRITE`)을 기다리는 요청이 커넥션 10개를 모두 잡았고, 커밋한 요청은 `@TransactionalEventListener(AFTER_COMMIT)` 알림 리스너의 `REQUIRES_NEW`가 두 번째 커넥션을 기다렸다. 이 동안 첫 커넥션은 반납되지 않았다. 30초 커넥션 타임아웃 뒤 like_count는 10 증가했고 알림은 0건 저장됐다.

| 구간 | Hikari active | Hikari pending | 커넥션 타임아웃 | 커넥션 획득 최대 (ms) | Tomcat busy |
| --- | ---: | ---: | ---: | ---: | ---: |
| 리뷰 작성 | 9 | 0 | 0 | 107 | 50 |
| 좋아요 | 10 | 100 | 100 | 30,149 | 102 |

## 변경

- `V4` 마이그레이션: `reviews (user_id, book_id) where deleted_at is null` 부분 유니크 인덱스, `reviews.version`, 파워 유저 정렬용 부분 인덱스 4개를 추가했다. 기존 `large` 시드에 0.213초 걸렸다.
- `LockTemplate`이 자원별 설정 전략으로 새 트랜잭션을 열고 작업을 실행한다. 리뷰 서비스는 트랜잭션 밖에서 호출하므로 Redisson 락이나 재시도 대기 중에는 DB 커넥션을 잡지 않는다.

| 전략 | 도서 평점 (`book_rating`) | 리뷰 좋아요 (`review_like`) |
| --- | --- | --- |
| `optimistic-retry` | `Book.@Version` 충돌 시 새 트랜잭션으로 재시도 (최대 20회, 10~150ms 지수 백오프 + jitter) | `Review.@Version` 충돌과 `review_likes` 유니크 충돌 시 재시도 |
| `pessimistic` | 도서 행 `PESSIMISTIC_WRITE` 후 리뷰 행 순서로 잠금 | 리뷰 행 `PESSIMISTIC_WRITE` |
| `redisson` | `lock:book-rating:{bookId}` 획득 → 트랜잭션 커밋 → 해제 | `lock:review-like:{reviewId}` 획득 → 트랜잭션 커밋 → 해제 |

- 활성 리뷰 유니크 위반(SQLState `23505`)은 `REVIEW_ALREADY_EXISTS`(409)로 바꾼다.
- 댓글 삭제는 작성과 같은 리뷰 행 락을 먼저 잡은 뒤 댓글을 읽고, `comment_count > 0`일 때만 차감한다.
- 락 지표: `deokhugam_lock_acquire_seconds{strategy,resource}`, `deokhugam_lock_acquire_total{strategy,resource,outcome}`. 비관적 락은 `SELECT ... FOR UPDATE`가 돌아올 때까지, 낙관적 재시도는 첫 시도부터 커밋 성공까지, Redisson은 `tryLock` 대기 시간을 기록한다.

## After k6

각 전략 3회 실행에서 지표별로 구한 중앙값이고 괄호는 최솟값–최댓값이다. 지연 단위는 ms다.

| 전략 | 시나리오 | 2xx / 요청 | 409 | 5xx | p50 | p95 | p99 | 최대 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| optimistic-retry | `review_same_book` | 50 / 50 | 0 | 0 | 348.60 (325.77–359.11) | 788.10 (749.74–902.05) | 1,022.85 (938.43–1,065.46) | 1,099.47 (1,038.30–1,179.79) |
| pessimistic | `review_same_book` | 50 / 50 | 0 | 0 | 258.30 (236.90–267.39) | 348.67 (327.49–368.08) | 357.16 (333.75–375.52) | 358.58 (334.58–378.29) |
| redisson | `review_same_book` | 50 / 50 | 0 | 0 | 278.35 (272.65–285.27) | 407.57 (396.76–440.00) | 417.34 (408.12–451.08) | 420.12 (411.29–454.45) |
| optimistic-retry | `review_duplicate` | 1 / 10 | 9 (`REVIEW_ALREADY_EXISTS`) | 0 | 65.40 (61.09–72.16) | 65.93 (61.24–72.53) | 65.96 (61.25–72.53) | 65.97 (61.25–72.53) |
| pessimistic | `review_duplicate` | 1 / 10 | 9 (`REVIEW_ALREADY_EXISTS`) | 0 | 31.26 (30.08–31.99) | 34.71 (34.10–36.25) | 35.15 (34.41–36.70) | 35.26 (34.49–36.82) |
| redisson | `review_duplicate` | 1 / 10 | 9 (`REVIEW_ALREADY_EXISTS`) | 0 | 40.98 (27.34–61.64) | 51.69 (35.07–71.55) | 52.50 (35.97–72.49) | 52.70 (36.20–72.72) |

| 전략 | `like_hot_review` 요청 | 2xx | 5xx | RPS | p50 | p95 | p99 | 최대 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| optimistic-retry | 90 / 90 / 90 | 0 | 90 | 3.60 | 30,181.61 | 30,214.31 | 30,229.44 | 30,230.89 |
| pessimistic | 90 / 90 / 90 | 0 | 90 | 3.60 | 30,162.24 | 30,179.04 | 30,181.29 | 30,181.34 |
| redisson | 7,540 / 7,631 / 7,514 | 100% | 0 | 301.60 (300.56–305.24) | 328.64 (322.48–329.35) | 472.59 (471.35–478.72) | 651.29 (644.44–668.91) | 988.12 (965.98–990.57) |

RPS는 25초 측정 구간의 완료 요청 수로 계산했다. optimistic-retry와 pessimistic의 좋아요는 세 번 모두 Before와 같은 형태로 멈췄고, 각 실행에서 커밋된 10건은 k6 종료 시점까지 응답하지 못했다.

## Prometheus

`/actuator/prometheus`를 약 0.25초 간격으로 읽었다. 게이지는 구간 최댓값, 커넥션 획득 평균은 타이머 합계 증가분을 횟수 증가분으로 나눴다(워밍업 GET 포함). 3회 값을 나열했다.

| 전략 | 구간 | Hikari active | Hikari pending | 커넥션 타임아웃 | 획득 평균 (ms) | 획득 최대 (ms) |
| --- | --- | --- | --- | --- | --- | --- |
| optimistic-retry | 리뷰 작성 | 6 / 7 / 10 | 0 / 0 / 0 | 0 / 0 / 0 | 0.63 / 0.67 / 0.73 | 97 / 112 / 111 |
| pessimistic | 리뷰 작성 | 8 / 10 / 8 | 0 / 0 / 0 | 0 / 0 / 0 | 0.95 / 1.02 / 0.99 | 234 / 247 / 237 |
| redisson | 리뷰 작성 | 9 / 10 / 8 | 0 / 0 / 0 | 0 / 0 / 0 | 0.00 / 0.01 / 0.01 | 1 / 1 / 1 |
| optimistic-retry | 좋아요 | 10 / 10 / 10 | 100 / 100 / 100 | 100 / 100 / 100 | 271.10 / 269.51 / 280.23 | 30,153 / 30,150 / 30,180 |
| pessimistic | 좋아요 | 10 / 10 / 10 | 100 / 100 / 100 | 100 / 100 / 100 | 276.43 / 276.04 / 269.40 | 30,157 / 30,149 / 30,151 |
| redisson | 좋아요 | 7 / 9 / 9 | 0 / 0 / 0 | 0 / 0 / 0 | 0.00 / 0.00 / 0.00 | 2 / 3 / 2 |

락 지표는 구간 시작 전후의 카운터 차이와 타이머 평균·최대다.

| 전략 | 자원 | acquired | retry | 획득 평균 (ms) | 획득 최대 (ms) |
| --- | --- | --- | --- | --- | --- |
| optimistic-retry | `book_rating` | 51 / 51 / 51 | 157 / 177 / 176 | 325.84 / 340.41 / 337.62 | 975.83 / 1,035.79 / 1,107.88 |
| pessimistic | `book_rating` | 60 / 60 / 60 | - | 38.88 / 41.58 / 39.65 | 92.92 / 106.93 / 95.46 |
| redisson | `book_rating` | 60 / 60 / 60 | - | 177.98 / 178.53 / 180.55 | 347.56 / 378.70 / 346.12 |
| optimistic-retry | `review_like` | 0 / 0 / 0 | 45 / 45 / 45 | - | - |
| pessimistic | `review_like` | 10 / 10 / 10 | - | 33.02 / 35.77 / 38.18 | 50.99 / 52.65 / 56.42 |
| redisson | `review_like` | 7,540 / 7,631 / 7,514 | - | 330.38 / 324.69 / 331.29 | 970.74 / 918.81 / 956.49 |

- 리뷰 작성 60건(50 + 10) 중 optimistic-retry는 `REVIEW_ALREADY_EXISTS`로 끝난 9건이 acquired에 들어가지 않는다. 재시도 소진(`retry_exhausted`)과 Redisson 대기 초과(`timeout`)는 모든 실행에서 0건이었다.
- optimistic-retry 좋아요의 커밋 10건은 커밋 후 리스너가 끝나지 않아 측정 구간 안에 acquired로 기록되지 않았다.

## PostgreSQL

정합성 SQL은 각 실행이 끝난 뒤 실행했다. 모든 After 실행(9회)에서 아래 오차는 0이었다.

| 항목 | Before | optimistic-retry | pessimistic | redisson |
| --- | ---: | ---: | ---: | ---: |
| 저장된 리뷰 (`review_same_book`) | 6 | 50 / 50 / 50 | 50 / 50 / 50 | 50 / 50 / 50 |
| 중복 사용자의 활성 리뷰 | 1 | 1 / 1 / 1 | 1 / 1 / 1 | 1 / 1 / 1 |
| 전체 중복 활성 리뷰 | 0 | 0 | 0 | 0 |
| `books.review_count` − 실제 활성 리뷰 수 | 0 | 0 | 0 | 0 |
| `books.rating_sum` − 실제 평점 합 | 0 | 0 | 0 | 0 |
| `reviews.like_count` − `review_likes(liked)` 수 | 0 | 0 | 0 | 0 |
| 실행 후 `like_count` (측정 전 1,001) | 1,011 | 1,011 × 3 | 1,011 × 3 | 1,063 / 1,032 / 1,087 |
| 저장된 좋아요 알림 | 0 | 0 × 3 | 0 × 3 | 3,801 / 3,831 / 3,800 |
| `pg_stat_database` xact_rollback 증가분 | 53 | 211 / 231 / 230 | 9 / 9 / 9 | 9 / 9 / 9 |

Redisson 실행에서 알림 수는 좋아요가 켜진 토글 수와 같다. 커밋 후 리스너가 모든 요청에서 정상 실행됐다.

파워 유저 목록 쿼리는 [대시보드·도서 읽기 캐시 측정](02-redis-cache-and-stampede.md)에서 캡처한 DAILY 첫 페이지 SQL을 V4 적용 후 다시 `EXPLAIN (ANALYZE, BUFFERS)`로 실행했다.

| 쿼리 | V3 | V4 |
| --- | --- | --- |
| 파워 유저 목록 | Seq Scan 49,000행 + top-N heapsort, 22.021ms, shared hit 9,806 | `idx_users_ranking_daily` Index Scan Backward 21행, 0.049ms, shared hit 24 |
| 파워 유저 전체 건수 | Seq Scan, 14.664ms | Seq Scan, 16.501ms |
| 첫 행보다 앞선 순위 건수 | Seq Scan, 14.282ms | Seq Scan, 15.923ms |

인덱스는 `(ranking_published_on, <score> desc, created_at, id)`이며, 정방향 스캔이 `direction=ASC`(점수 내림차순, 가입 오름차순), 역방향 스캔이 `direction=DESC` 정렬과 일치한다. 건수 쿼리 2개는 시드 사용자 49,000명이 모두 같은 공개 기준일에 속해 계획이 바뀌지 않았다.

## 기본 전략

| 설정 | 기본값 | 근거 |
| --- | --- | --- |
| `app.lock.book-rating-strategy` | `pessimistic` | 같은 도서 50건 동시 작성에서 p95 348.67ms로 가장 낮았다(redisson 407.57ms, optimistic-retry 788.10ms). 롤백 9건으로 optimistic-retry(211~231건)보다 적었고, 작성 경로에 커밋 후 리스너가 없어 커넥션 대기가 생기지 않았다. |
| `app.lock.review-like-strategy` | `redisson` | 세 전략 중 유일하게 핫 리뷰 좋아요를 처리했다(2xx 100%, 301.60 RPS, p99 651.29ms). 락을 기다리는 요청이 커넥션을 잡지 않아 Hikari pending이 0이었다. |

두 값은 `LOCK_BOOK_RATING_STRATEGY`, `LOCK_REVIEW_LIKE_STRATEGY` 환경변수로 바꿀 수 있다.

## 남은 문제

- 좋아요 실패의 직접 원인은 커밋 후 리스너(`NotificationApplicationService`, `UserCommandService.apply`)가 `REQUIRES_NEW`로 커넥션을 추가로 요청하는 동안 원래 트랜잭션의 커넥션이 반납되지 않는 구조다. Redisson은 리뷰당 트랜잭션 진입을 1개로 제한해 이 상황을 피한다. 서로 다른 리뷰 10개 이상에 좋아요가 동시에 몰려 락 보유 요청이 풀 크기 이상이 되면 같은 대기가 생길 수 있다. 리스너 비동기화 또는 Outbox 전환이 필요하다.
- 비관적 락은 대기 중에도 커넥션을 잡는다. 도서 하나에 동시 작성이 풀 크기보다 훨씬 많아지면 다른 API의 커넥션 대기로 번질 수 있다.
- 측정 구간이 짧고 단일 머신이다. 리뷰 작성 시나리오는 50건 1회 버스트라 지연 백분위의 표본이 작다.

## 재현

1. [성능 측정 기준](00-methodology.md)에 따라 인프라를 기동하고 Flyway `V1`~`V8`을 적용한다. 앱을 종료한 뒤 `./perf/seed/run-seed.sh large`로 시드를 적재한다.
2. `./perf/scripts/prepare-lock-contention.sh`로 대상과 사용자별 토큰(`perf/results/lock-contention-targets.json`, 6시간 유효)을 만든다. 원래 값은 `perf_backup` 스키마에 한 번만 보관한다.
3. `./gradlew --no-daemon bootJar` 후 전략마다 앱을 재시작한다. 당시 측정은 동기 리스너 기준이므로 `EVENTS_DELIVERY_MODE=in-process`로 실행한다.

   ```sh
   EVENTS_DELIVERY_MODE=in-process \
   LOCK_BOOK_RATING_STRATEGY=redisson LOCK_REVIEW_LIKE_STRATEGY=redisson \
     java -jar build/libs/deokhugam-0.0.1-SNAPSHOT.jar \
     --spring.profiles.active=dev --app.security.bootstrap-admin.enabled=false \
     --server.tomcat.mbeanregistry.enabled=true \
     --logging.level.com.sprint.deokhugam.common.web.filter.MdcLoggingFilter=WARN
   ```

4. `./perf/scripts/run-lock-contention.sh <label>`을 실행한다. 대상 상태를 원복한 뒤 리뷰 작성과 좋아요 모드를 차례로 실행하고, `perf/results/lock-<label>.*`에 k6 요약, Prometheus 샘플, `pg_stat_database` 스냅샷, 정합성 결과를 남긴다.
5. 측정을 마치면 `RESET_ONLY=true ./perf/scripts/run-lock-contention.sh reset`으로 대상 상태를 시드 값으로 되돌린다.
