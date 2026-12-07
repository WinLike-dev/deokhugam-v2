# Spring Batch Chunk 전환과 재실행

## 1. 인기 도서·인기 리뷰 순위 배치

### 측정 조건

2026-12-08 KST, Apple M2 macOS 26.5.1에서 Java 21.0.13.1, PostgreSQL 15.20, Redis 7.4.12를 사용했다. 앱은 호스트에서, PostgreSQL과 Redis는 Docker에서 실행했다. 시드는 `large`(사용자 50,000, 도서 50,000, 리뷰 200,000, 좋아요 400,000)이고 기준일은 `2026-12-08`이다.

Before는 이 변경 전 `a8cff3c`, After는 이 변경을 적용한 앱이다. 측정용 임시 실행기를 앱 안에 넣어 기간마다 다음 순서로 실행했다. 이 실행기는 커밋하지 않았다.

1. `System.gc()` 후 500ms 대기하고 기준 힙을 읽는다.
2. 배치를 실행하는 동안 10ms 간격으로 `jvm_memory_used_bytes{area="heap"}` 합계를 읽어 최댓값을 남긴다.
3. 종료 후 `jvm_gc_pause_seconds`의 횟수·합계 증가분, GC 알림의 최대 일시 정지 시간, 스레드 할당량 증가분을 기록한다.

| 대상 | Before | After |
| --- | --- | --- |
| 인기 도서 | `popularBookRankingJob` Tasklet 1개 (`PopularBookRankingUseCaseService`) | `popularBookRankingJob` 순위 Step(chunk 500) + 정리 Step |
| 인기 리뷰 | `@Scheduled`에서 `PopularReviewApplicationService.aggregatePopularReviews` 직접 호출 | `popularReviewRankingJob` 순위 Step(chunk 500) + 정리 Step |

기간마다 1회 워밍업 뒤 3회 실행한 중앙값이다. 인기 도서는 실행 전 같은 기준일 행을 지워 Before가 매번 새로 insert 하도록 맞췄다. 힙은 `-Xms1g -Xmx1g`와 `-Xms256m -Xmx256m` 두 조건으로 측정했다. G1 GC 기본 설정이다.

### Before

v1.0이 기간마다 힙에 올리는 행 수다.

| 기간 | 도서 `Book` 엔티티 | 좋아요 `Map<UUID, Long>` | 댓글 `Map<UUID, Long>` |
| --- | ---: | ---: | ---: |
| DAILY | 1,795 | 10,013 | 5,018 |
| WEEKLY | 12,505 | 70,059 | 35,080 |
| MONTHLY | 40,019 | 176,341 | 114,402 |
| ALL_TIME | 50,000 | 200,000 | 150,100 |

- 인기 도서는 기간 안 리뷰가 있는 도서 전체를 `Book` 엔티티로 읽어 메모리에서 정렬한 뒤 20위까지 저장한다.
- 인기 리뷰는 좋아요·댓글 수를 리뷰별로 센 두 Map을 합쳐 정렬한다. `BATCH_JOB_EXECUTION` 기록이 없어 실패 여부와 재시작 지점을 남기지 않는다.
- `spring-boot-starter-batch`만 있어 JobRepository가 `ResourcelessJobRepository`였다. DB에 `batch_%` 테이블은 0개였다.

같은 `(period, baseDate)`로 인기 도서 잡을 다시 실행하면 4개 기간 모두 실패했다.

| 기간 | 1회차 재실행 | 2회차 재실행 | 원인 |
| --- | --- | --- | --- |
| DAILY ~ ALL_TIME | FAILED | FAILED | `duplicate key value violates unique constraint "uk_popular_books_period_base_date_book"` |

Tasklet이 기존 스냅샷을 지우지 않고 insert 하기 때문이다. 메타데이터가 저장되지 않아 같은 파라미터의 재실행 자체는 막히지 않고, DB 제약에서 실패한다.

### 변경

- `spring-boot-starter-batch-jdbc`로 바꾸고 `V5__init_spring_batch_metadata.sql`에 Spring Batch 6.0.5의 `schema-postgresql.sql`을 그대로 넣었다. `spring.batch.jdbc.initialize-schema=never`라 메타데이터 테이블은 Flyway만 관리한다.
- `PopularReviewPeriod`와 사용자 랭킹의 `RankingPeriod`를 `common.ranking.RankingPeriod` 하나로 합쳤다. API 파라미터, JSON, DB 문자열 값은 그대로다.
- 순위 Step은 DB에서 집계·정렬한 상위 20행만 `JdbcCursorItemReader`로 읽는다. 기간 안 행 수와 관계없이 애플리케이션이 받는 행은 기간당 최대 20개다.
- 인기 도서 Writer는 `ON CONFLICT (period, base_date, book_id) DO UPDATE`로 upsert 하고, 정리 Step이 이번 실행에서 쓰지 않은 같은 기준일 행을 지운다.
- 인기 리뷰 Writer는 이번에 쓴 리뷰 행을 교체하고 정리 Step이 나머지를 지운다. 새로 10위 안에 든 리뷰만 `NotifyEvent.ranked`를 발행한다.
- 잡이 `COMPLETED`로 끝나면 해당 기간의 캐시를 지우고 첫 페이지를 다시 채운다.
- 순위 Step은 `TransientDataAccessException`을 최대 3회 재시도하고, `BusinessException`은 최대 10건까지 건너뛴다.
- 잡 파라미터는 `period`, `baseDate`, `runId`다. 스케줄러와 관리자 API는 매번 새 `runId`로 실행하므로 같은 기준일도 다시 돌릴 수 있다.
- 두 스케줄러는 `BatchScheduleLock`(Redisson `lock:batch:{jobName}`, `tryLock(0, 10분)`)을 잡은 인스턴스에서만 `JobOperator`로 실행한다. 끝난 뒤 30초 동안 완료 표시를 남겨 다른 인스턴스가 같은 회차를 다시 돌리지 않게 한다.
- `app.batch.v2-enabled=false`(`BATCH_V2_ENABLED`)면 v1.0 경로로 실행한다.
- 지표: `deokhugam_batch_job_duration_seconds{job,status}`, `deokhugam_batch_items_total{job,step,type=read|write|skip}`.
- 수동 실행: `POST /api/admin/batches/{jobName}/run?period=&baseDate=&runId=` (ADMIN). `period`를 빼면 4개 기간을 차례로 실행한다.

### After

단위는 ms와 MB다. 힙 증가는 기준 힙 대비 최댓값 증가분이다.

`-Xmx1g`

| 잡 | 기간 | 실행 시간 Before | After | 힙 최댓값 Before | After | 힙 증가 Before | After | 할당량 Before | After |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 인기 도서 | DAILY | 73.6 | 134.2 | 75.2 | 64.3 | 13.0 | 1.0 | 12.1 | 1.0 |
| 인기 도서 | WEEKLY | 161.7 | 141.4 | 140.3 | 64.3 | 78.0 | 1.0 | 77.1 | 1.0 |
| 인기 도서 | MONTHLY | 366.1 | 182.9 | 309.3 | 64.3 | 246.0 | 2.0 | 245.3 | 1.0 |
| 인기 도서 | ALL_TIME | 492.1 | 208.4 | 393.2 | 64.3 | 330.0 | 2.0 | 326.7 | 1.0 |
| 인기 도서 | 합계 | 1,093.5 | 666.9 | | | | | | |
| 인기 리뷰 | DAILY | 110.5 | 155.0 | 66.2 | 64.3 | 4.0 | 1.0 | 5.1 | 0.9 |
| 인기 리뷰 | WEEKLY | 195.6 | 236.2 | 99.3 | 64.3 | 37.0 | 1.0 | 33.0 | 0.9 |
| 인기 리뷰 | MONTHLY | 393.7 | 416.0 | 156.3 | 64.3 | 94.0 | 1.0 | 88.6 | 0.9 |
| 인기 리뷰 | ALL_TIME | 547.2 | 444.1 | 208.3 | 65.4 | 146.0 | 2.0 | 139.6 | 0.9 |
| 인기 리뷰 | 합계 | 1,247.0 | 1,251.3 | | | | | | |

`-Xmx256m`

| 잡 | 기간 | 실행 시간 Before | After | 힙 증가 Before | After | GC 횟수 Before | After | GC 합계 Before | After | GC 최대 Before | After |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 인기 도서 | DAILY | 76.3 | 132.7 | 12.0 | 2.0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 인기 도서 | WEEKLY | 164.0 | 142.0 | 77.0 | 1.0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 인기 도서 | MONTHLY | 385.8 | 177.8 | 92.5 | 2.0 | 8 | 0 | 50 | 0 | 11 | 0 |
| 인기 도서 | ALL_TIME | 536.7 | 210.5 | 134.8 | 1.0 | 13 | 0 | 70 | 0 | 8 | 0 |
| 인기 도서 | 합계 | 1,162.8 | 663.0 | | | 21 | 0 | 120 | 0 | 11 | 0 |
| 인기 리뷰 | DAILY | 104.8 | 158.9 | 4.0 | 1.0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 인기 리뷰 | WEEKLY | 199.8 | 230.5 | 11.0 | 2.0 | 3 | 0 | 8 | 0 | 3 | 0 |
| 인기 리뷰 | MONTHLY | 408.1 | 415.8 | 94.0 | 3.0 | 3 | 0 | 8 | 0 | 3 | 0 |
| 인기 리뷰 | ALL_TIME | 542.3 | 447.3 | 119.5 | 1.0 | 6 | 0 | 57 | 0 | 18 | 0 |
| 인기 리뷰 | 합계 | 1,255.0 | 1,252.5 | | | 12 | 0 | 73 | 0 | 18 | 0 |

GC 열은 3회 실행의 합계(횟수, 일시 정지 ms)와 최댓값(ms)이다. `-Xmx1g`에서는 Before와 After 모두 측정 구간 안 GC가 0회였다.

- 기간 안 행 수에 비례하던 힙 증가와 할당량이 기간과 관계없이 1~3MB가 됐다. 256MB 힙에서 Before는 인기 도서 MONTHLY·ALL_TIME, 인기 리뷰 WEEKLY~ALL_TIME에서 GC가 발생했고 After는 0회였다.
- 인기 도서는 MONTHLY 366.1→182.9ms, ALL_TIME 492.1→208.4ms로 줄었다. 엔티티 로딩과 메모리 정렬이 빠졌다.
- DAILY는 두 잡 모두 느려졌다(도서 73.6→134.2ms, 리뷰 110.5→155.0ms). 인기 리뷰 WEEKLY·MONTHLY도 Before보다 느리고, 인기 리뷰 합계는 Before와 같다. 집계 SQL이 짧은 기간에서는 JDBC JobRepository 기록, 정리 Step, 캐시 갱신 비용이 더 크다.

After 잡 내부 시간이다(`batch_job_execution`, `batch_step_execution`의 시작·종료 시각, 6회 중앙값).

| 잡 | 기간 | 잡 전체 | 순위 Step | 정리 Step |
| --- | --- | ---: | ---: | ---: |
| 인기 도서 | DAILY | 95.9 | 46.6 | 7.3 |
| 인기 도서 | WEEKLY | 106.1 | 65.6 | 5.6 |
| 인기 도서 | MONTHLY | 145.3 | 105.3 | 6.1 |
| 인기 도서 | ALL_TIME | 172.0 | 126.3 | 6.5 |
| 인기 리뷰 | DAILY | 119.6 | 79.5 | 6.3 |
| 인기 리뷰 | WEEKLY | 198.1 | 158.7 | 6.2 |
| 인기 리뷰 | MONTHLY | 379.4 | 337.8 | 6.9 |
| 인기 리뷰 | ALL_TIME | 410.9 | 370.8 | 5.6 |

잡 전체에서 두 Step을 뺀 약 33~42ms는 잡·Step 메타데이터 기록과 리스너 시간이다. 바깥 실행 시간과의 차이(약 33~38ms)는 `JobOperator.start`의 JobInstance 조회·생성과 완료 후 캐시 갱신이다.

### 결과 일치와 재실행

Before 결과를 `bench` 스키마에 복사해 두고 After 결과와 비교했다.

| 기간 | 인기 도서 `(book_id, rank)` 차이 | 인기 리뷰 `(rank, score, like_count, comment_count)` 차이 |
| --- | ---: | ---: |
| DAILY | 0 | 0 |
| WEEKLY | 0 | 0 |
| MONTHLY | 0 | 0 |
| ALL_TIME | 0 | 0 |

인기 리뷰는 점수·좋아요·댓글 수가 같은 리뷰가 많아 동점 구간의 `review_id`는 v1.0의 메모리 정렬 순서와 다를 수 있다. After는 동점이면 댓글 수, 리뷰 id 순으로 고정했다.

After에서 측정을 마친 뒤 4개 기간을 같은 기준일·새 `runId`로 두 번씩 더 실행했다.

| 항목 | 결과 |
| --- | --- |
| 잡 상태 | 16회 모두 `COMPLETED` (read 20, write 20, skip 0) |
| 재실행 전후 행 비교 | 인기 도서(`id` 포함), 인기 리뷰 모두 동일, 기간당 20행 |
| 랭킹 알림 수 | 재실행 전 23 → 재실행 후 23 |
| `batch_job_execution` | 48행, 모두 `COMPLETED` |

Before의 인기 리뷰 경로도 같은 순위를 다시 계산하면 알림을 추가하지 않았다(워밍업 뒤 3회 동안 알림 수 변화 0).

### Prometheus

After `-Xmx1g` 실행 종료 시점의 `/actuator/prometheus` 값이다. 잡별 24회(워밍업 포함 16회 + 재실행 8회)다.

| 지표 | 인기 도서 | 인기 리뷰 |
| --- | ---: | ---: |
| `deokhugam_batch_job_duration_seconds_count{status="COMPLETED"}` | 24 | 24 |
| `deokhugam_batch_job_duration_seconds_sum` (s) | 2.798 | 6.590 |
| `deokhugam_batch_job_duration_seconds_max` (s) | 0.177 | 0.423 |
| `deokhugam_batch_items_total{type="read"}` | 480 | 480 |
| `deokhugam_batch_items_total{type="write"}` | 480 | 480 |
| `deokhugam_batch_items_total{type="skip"}` | 0 | 0 |

### 순위 SQL과 Reader

`EXPLAIN (ANALYZE, TIMING OFF)`를 4회 실행하고 2~4회의 중앙값을 적었다. `work_mem`은 기본값 4MB다.

전체 집계에 window로 순위를 매긴 뒤 20위로 자르는 방식과 `ORDER BY ... LIMIT 20`으로 상위만 고른 뒤 순위를 붙이는 방식을 비교했다.

| SQL | 기간 | window 후 자르기 | 상위 20 선택 후 순위 |
| --- | --- | --- | --- |
| 인기 도서 | MONTHLY | 68.3ms, external merge 2,752kB | 59.9ms, top-N heapsort 27kB |
| 인기 도서 | ALL_TIME | 96.5ms, external merge 2,848kB | 83.0ms, top-N heapsort 27kB |
| 인기 리뷰 | MONTHLY | 367.8ms, external merge 9,144kB | 338.8ms, top-N heapsort 27kB |
| 인기 리뷰 | ALL_TIME | 403.1ms, external merge 9,816kB | 338.8ms, top-N heapsort 27kB |

기간 경계를 리터럴로 넣은 경우와 바인딩 파라미터로 넘겨 generic plan이 쓰인 경우(`plan_cache_mode=force_generic_plan`)다. PgJDBC는 같은 SQL을 5번 실행하면 서버 측 prepared statement로 바꾸고, 그 뒤에는 PostgreSQL이 generic plan을 고를 수 있다.

| SQL | 기간 | 리터럴 | generic plan |
| --- | --- | ---: | ---: |
| 인기 도서 | DAILY | 12.7 | 4.5 |
| 인기 도서 | WEEKLY | 22.3 | 25.5 |
| 인기 도서 | MONTHLY | 59.9 | 112.3 |
| 인기 리뷰 | DAILY | 38.4 | 27.5 |
| 인기 리뷰 | WEEKLY | 144.3 | 117.8 |
| 인기 리뷰 | MONTHLY | 338.8 | 306.2 |

generic plan은 인기 도서 MONTHLY에서 1.9배 느렸고 나머지는 비슷하거나 빨랐다. 실행 횟수에 따라 계획이 바뀌지 않도록 리터럴 경계를 쓴다. 경계는 `RankingPeriod`가 계산한 `Instant`라 사용자 입력이 들어가지 않는다.

`JdbcPagingItemReader`는 `setMaxRows(pageSize)`로 실행한다. 행 수 제한이 걸린 실행에서는 PostgreSQL이 병렬 계획을 쓰지 않는다. 병렬을 끈 조건(`max_parallel_workers_per_gather=0`)과 비교했다.

| SQL | 기간 | 병렬 허용 | 병렬 없음 |
| --- | --- | --- | --- |
| 인기 리뷰 | DAILY | 38.4ms, workers 2 | 65.4ms |
| 인기 리뷰 | WEEKLY | 144.3ms, workers 2 | 128.8ms |
| 인기 리뷰 | MONTHLY | 338.8ms, 병렬 계획 아님 | 304.6ms |
| 인기 도서 | 전체 | 병렬 계획 아님 | - |

병렬 여부의 영향은 기간마다 방향이 달랐다. 결과가 최대 20행이라 페이지를 나눌 이유가 없어 작성한 SQL을 그대로 한 번 실행하는 `JdbcCursorItemReader`를 쓴다.

### 남은 문제

- 기간당 20행이라 chunk(500)는 항상 1청크다. 청크 단위 재시작보다 메타데이터 기록과 Step 상태 관리가 주된 효과다.
- 재시도는 청크 트랜잭션 안에서 다시 실행한다. PostgreSQL은 오류가 난 트랜잭션의 이후 SQL을 거부하므로 DB 오류 대부분은 재시도로 회복되지 않는다. 이 경우 잡이 `FAILED`로 남고 새 `runId`로 다시 실행한다.
- 짧은 기간에서는 잡 실행 비용 때문에 v1.0보다 느리다. 하루 1회 자정 실행 기준으로 4개 기간 합계는 인기 도서 1,093.5→666.9ms, 인기 리뷰 1,247.0→1,251.3ms다.
- 인기 리뷰 순위 SQL은 ALL_TIME에서도 약 340ms가 걸린다. 좋아요 400,000행 집계가 대부분이다.

### 재현

1. [성능 측정 기준](00-methodology.md)의 흐름으로 PostgreSQL과 Redis를 실행하고 `./perf/seed/run-seed.sh large`로 시드를 적재한다.
2. `./gradlew --no-daemon bootJar` 후 앱을 실행한다.

   ```sh
   java -Xms1g -Xmx1g -jar build/libs/deokhugam-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev
   ```

3. 관리자 토큰으로 잡을 실행한다. `period`를 빼면 4개 기간을 차례로 실행하고, `runId`를 같은 값으로 다시 보내면 409를 받는다.

   ```sh
   curl -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
     "http://localhost:8080/api/admin/batches/popularBookRankingJob/run?baseDate=2026-12-08"
   curl -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
     "http://localhost:8080/api/admin/batches/popularReviewRankingJob/run?period=ALL_TIME&baseDate=2026-12-08"
   ```

4. 응답의 `readCount`, `writeCount`, `skipCount`와 `/actuator/prometheus`의 `deokhugam_batch_*`, `batch_job_execution`·`batch_step_execution`을 확인한다.
5. v1.0 경로와 비교하려면 `BATCH_V2_ENABLED=false`로 실행한다. 이 경우 자정 스케줄러만 v1.0 경로를 쓴다.

## 2. 파워 유저 마감·탈퇴 회원·만료 알림 정리 배치

### 측정 조건

섹션 1과 같은 장비·버전(2026-12-08 KST, Apple M2 macOS 26.5.1, Java 21.0.13.1, PostgreSQL 15.20, Redis 7.4.12)에서 측정했다. 시드는 `large`이고 여기에 측정용 데이터를 더했다.

| 대상 | 값 |
| --- | ---: |
| 활성 사용자(마감 대상, 어제 기준으로 초기화) | 49,000 |
| 탈퇴 만료 사용자 | 1,000 |
| 만료 확인 알림(10일 전 확인) | 10,000 |
| 누락 복구용 3일 경과 사용자 | 100 |

Before는 이 변경 전 `UserRankingScheduler`·`UserBatchConfig`·`NotificationScheduler` 경로, After는 이 변경을 적용한 앱이다. 힙·GC 측정 방법은 섹션 1과 같다(`System.gc()` 후 기준 힙, 실행 중 10ms 간격 최댓값, 종료 후 `jvm_gc_pause_seconds` 증가분).

| 대상 | Before | After |
| --- | --- | --- |
| 파워 유저 마감 | `UserRankingScheduler`가 사용자마다 `closeRanking`을 `REQUIRES_NEW`로 호출 | `powerUserCloseJob` Keyset Paging Step(chunk 500) |
| 탈퇴 회원 정리 | `UserBatchConfig`가 `ListItemReader`로 20건씩 조회 | `accountPurgeJob` Keyset Paging + Chunk |
| 만료 알림 정리 | `NotificationScheduler`가 `NotificationCleaner.deleteConfirmed` 단일 `DELETE` | `notificationCleanupJob` Keyset Paging Step(chunk 500) |

### Before

파워 유저 마감(`powerUserCloseJob`, 49,000명)

| 항목 | 값 |
| --- | ---: |
| 실행 시간 | 52,645.8ms |
| 트랜잭션 | 49,005 |
| 힙 | 65.5 → 216.6 MiB |
| GC | 23회 / 40ms |
| 3일 누락 사용자 100명 | `INVALID_INPUT` 전량 실패(`pending=100`) |

- 사용자마다 `REQUIRES_NEW` 트랜잭션을 열어 N+1로 마감한다. 49,000명이면 트랜잭션이 49,005건이다.
- 하루치만 마감하는 `closeRanking`은 3일 이상 누락된 사용자에서 `INVALID_INPUT`으로 실패하고, 실패한 사용자는 다음 회차에도 그대로 남는다.

탈퇴 회원 정리(`accountPurgeJob`, 만료 1,000명)

| 항목 | 값 |
| --- | ---: |
| 1회 실행 시간 | 314.2ms |
| 삭제 | 20건(`pending=980`) |
| 예외 주입 | writer 내부 catch로 삼켜 `{status=COMPLETED, write_count=20, write_skip_count=0}` |

- `limit 20`인 `ListItemReader`와 `5m` 하드코딩. 1회 실행으로 20건만 지우고 980건이 남는다.
- 개별 삭제가 실패해도 writer가 예외를 삼켜 `skip=0`인 `COMPLETED`로 오판한다.

만료 알림 정리(`notificationCleanupJob`, 만료 확인 알림 10,000건)

| 항목 | 값 |
| --- | ---: |
| 실행 시간 | 29.8ms |
| 트랜잭션 | 1 |
| 메타데이터·청크·재시작·스케줄 락 | 없음(단일 `DELETE`) |

- `5m` 하드코딩 단일 `DELETE`라 한 문장이 10,000행을 지우는 동안 락을 계속 쥔다. 실행 기록을 남기지 않아 실패 여부와 재시작 지점을 알 수 없다.

### 변경

- 세 잡 모두 Keyset Paging Reader로 `id > :lastId order by id limit :pageSize`만 읽고, `for update`/`for no key update`로 청크 트랜잭션 안에서 대상 행만 잠근다.
- 파워 유저 마감은 `UserRankingStats.close(targetDate)`가 누락한 날을 하루씩 따라잡아 한 번에 공개한다.
- 탈퇴 회원 정리·만료 알림 정리는 `app.retention.withdrawn-user=7d`(`RETENTION_WITHDRAWN_USER`), `app.retention.confirmed-notification=7d`(`RETENTION_CONFIRMED_NOTIFICATION`)로 기준 시각을 계산한다.
- 청크 크기는 `app.batch.chunk-size=500`, 탈퇴 회원 정리는 `app.batch.purge-chunk-size=50`이다.
- 삭제 실패는 삼키지 않는다. 탈퇴 회원 정리는 `BusinessException`을 최대 10건까지 건너뛰고, 만료 알림 정리는 `DataIntegrityViolationException`을 건너뛴다. 건너뛴 건수는 `deokhugam_batch_items_total{type="skip"}`에 남는다.
- 파워 유저 마감은 `COMPLETED`일 때 파워 유저 캐시를 지우고 네 기간 첫 페이지를 다시 채운다.
- 세 잡의 스케줄러는 `BatchScheduleLock`(Redisson `lock:batch:{jobName}`)을 잡은 인스턴스에서만 실행하고, 관리자 API는 `POST /api/admin/batches/{jobName}/run`(ADMIN)이다.

### After

단위는 ms와 MiB다.

| 잡 | 항목 | Before | After |
| --- | --- | ---: | ---: |
| 파워 유저 마감 | 실행 시간 | 52,645.8 | 3,571.7 |
| 파워 유저 마감 | 트랜잭션 | 49,005 | 119(`commit_count=98`) |
| 파워 유저 마감 | read / write | - | 49,000 / 49,000 |
| 파워 유저 마감 | skip | - | 0 |
| 파워 유저 마감 | 힙 | 65.5 → 216.6 | 64.9 → 214.9 |
| 파워 유저 마감 | GC | 23회 / 40ms | 14회 / 22ms |
| 파워 유저 마감 | 3일 누락 100명 | `INVALID_INPUT`, `pending=100` | `COMPLETED`, `pending=0` |
| 탈퇴 회원 정리 | 실행 시간 | 314.2 | 2,066.9 |
| 탈퇴 회원 정리 | 삭제 | 20(`pending=980`) | 1,000(`pending=0`) |
| 탈퇴 회원 정리 | 트랜잭션 | - | 38(`commit_count=21`) |
| 탈퇴 회원 정리 | read / write | - | 1,000 / 1,000 |
| 탈퇴 회원 정리 | skip | - | 0 |
| 탈퇴 회원 정리 | 힙 | - | 69.6 → 156.6 |
| 탈퇴 회원 정리 | GC | - | 0회 |
| 만료 알림 정리 | 실행 시간 | 29.8 | 198.2 |
| 만료 알림 정리 | 트랜잭션 | 1 | 37(`commit_count=20`) |
| 만료 알림 정리 | read / write | - | 10,000 / 10,000 |
| 만료 알림 정리 | skip | - | 0 |
| 만료 알림 정리 | 힙 | - | 70.4 → 122.4 |
| 만료 알림 정리 | GC | - | 0회 |

- 파워 유저 마감은 52,645.8→3,571.7ms로 14.7배 줄었다. 사용자마다 열던 트랜잭션이 49,005→119건으로 줄어든 것이 대부분이다.
- 3일 이상 누락된 100명도 `COMPLETED`로 따라잡아 `pending=0`이 됐다. Before는 같은 100명이 매번 `INVALID_INPUT`으로 남았다.
- 탈퇴 회원 정리는 1회 실행에 1,000명을 전량 지웠다. 20건 한도로 49회 돌려야 하던 작업이 한 번에 끝난다. 대신 실행 시간은 314.2→2,066.9ms로 늘었다. 1,000명의 연관 데이터(리뷰·좋아요·댓글·알림·소셜 계정·Redis 세션)를 실제로 지우기 때문이다.
- 만료 알림 정리는 29.8→198.2ms로 느려졌다. 10,000행 단일 `DELETE` 대신 500행씩 20청크로 나눠 지우고 청크마다 메타데이터를 기록한다. 대량 삭제에서 락 점유 시간을 분산하고 재시작·관측성을 얻는 대가다.

### 중간 청크 실패와 재시작

49,000명을 대상으로 2번째 청크 쓰기 시점에 DB 예외를 주입하고, 같은 `JobParameters`(`targetDate`, `runId`)로 재시작했다.

| 실행 | execution_id | instance_id | status | commit_count | rollback_count | read_count | write_count | 감사 반영 |
| --- | ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 1차 | 7 | 7 | FAILED | 1 | 1 | 1,000 | 500 | 500 |
| 재시작 | 8 | 7 | COMPLETED | 97 | 0 | 48,500 | 48,500 | 누적 49,000 |

- 1차 실행은 1번째 청크 500건을 커밋한 뒤 2번째 청크에서 `FAILED`로 끝났다. `ExecutionContext` 체크포인트 `02b5ebba-66af-1c9d-98bc-6fb1fbc2ce3f`가 저장되고 DB 감사에는 500건만 남았다.
- 재시작은 `sameParams=true`로 같은 `instance_id=7`에서 체크포인트 이후부터 이어 실행했다. 누적 감사 `{updates=49,000, users=49,000}`으로 누락 0건, 중복 0건이다.

### Prometheus

`deokhugam_batch_items_total{job,step,type=read|write|skip}`과 `deokhugam_batch_job_duration_seconds{job,status}`로 노출된다. 1회 실행 기준이다.

| 지표 | powerUserCloseJob | accountPurgeJob | notificationCleanupJob |
| --- | ---: | ---: | ---: |
| `deokhugam_batch_items_total{type="read"}` | 49,000 | 1,000 | 10,000 |
| `deokhugam_batch_items_total{type="write"}` | 49,000 | 1,000 | 10,000 |
| `deokhugam_batch_items_total{type="skip"}` | 0 | 0 | 0 |

### 남은 문제

- 만료 알림 정리는 단일 벌크 삭제보다 느리다(29.8→198.2ms). 대상이 적을 때는 청크·메타데이터 오버헤드가 더 크다.
- 탈퇴 회원 정리는 사용자마다 연관 데이터를 순서대로 지운다. 한 사용자의 삭제가 실패하면 그 사용자만 건너뛰고 나머지를 처리하지만, 실패한 사용자는 다음 회차에 다시 시도된다.
- 파워 유저 마감의 `ExecutionContext` 체크포인트는 `lastProcessedId`(마지막으로 커밋한 사용자 id) 하나다. 청크 안에서 실패한 항목은 재시작 때 다시 읽는다.

### 재현

1. [성능 측정 기준](00-methodology.md)의 흐름으로 PostgreSQL과 Redis를 실행하고 `./perf/seed/run-seed.sh large`로 시드를 적재한다.
2. 활성 사용자를 어제 기준으로 초기화하고, 탈퇴 만료 사용자 1,000명·만료 확인 알림 10,000건·3일 경과 사용자 100명을 준비한다.
3. `./gradlew --no-daemon bootJar` 후 앱을 실행한다.

   ```sh
   java -Xms1g -Xmx1g -jar build/libs/deokhugam-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev
   ```

4. 관리자 토큰으로 세 잡을 실행한다.

   ```sh
   curl -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
     "http://localhost:8080/api/admin/batches/powerUserCloseJob/run?targetDate=2026-12-08"
   curl -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
     "http://localhost:8080/api/admin/batches/accountPurgeJob/run"
   curl -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
     "http://localhost:8080/api/admin/batches/notificationCleanupJob/run"
   ```

5. 재시작은 2번째 청크 쓰기에서 예외를 주입해 `FAILED`로 끝낸 뒤, 같은 `targetDate`와 `runId`로 다시 호출해 확인한다.
6. 응답의 `readCount`, `writeCount`, `skipCount`와 `/actuator/prometheus`의 `deokhugam_batch_*`, `batch_job_execution`·`batch_step_execution`·`batch_step_execution_context`를 확인한다.
