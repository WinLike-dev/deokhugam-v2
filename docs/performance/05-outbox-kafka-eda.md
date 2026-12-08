# Transactional Outbox + Kafka 기반 이벤트 전달

## 1. Before 실측 (동기 `@TransactionalEventListener` 결합)

### 측정 조건

2026-12-08 KST, Apple M2 macOS 26.5.1에서 Java 21.0.13.1, k6 2.4.0, PostgreSQL 15.20, Redis 7.4.12를 사용했다. 앱은 호스트에서, PostgreSQL과 Redis는 Docker에서 실행했다. 시드는 `large`(사용자 50,000, 도서 50,000, 리뷰 200,000, 좋아요 400,000, 댓글 200,000)이고, 동일 작성자 1명의 활성 리뷰 20건, 좋아요 이력 없는 활성 actor 100명을 준비했다. HikariCP 풀 최대는 10이다.

좋아요·댓글 트랜잭션이 커밋되면 같은 요청 스레드에서 `AFTER_COMMIT` 리스너가 실행된다. `NotificationApplicationService`와 `UserCommandService.apply`는 각각 `REQUIRES_NEW`로 새 커넥션을 요청한다.

### coupling (100 VU, 20초, 20개 리뷰에 좋아요 50% + 댓글 50% 혼합)

| 항목 | 값 |
| --- | ---: |
| 완료 요청 | 130 |
| RPS | 4.33 |
| 2xx | 0 |
| 4xx | 130 |
| 5xx | 0 |

| 지연 | 값 (ms) |
| --- | ---: |
| 평균 | 5,095.11 |
| p50 | 5,138.55 |
| p95 | 5,153.83 |
| p99 | 5,158.44 |
| 최대 | 5,159.94 |

Prometheus 피크

| 지표 | 값 |
| --- | ---: |
| `hikaricp_connections_active` | 10 |
| `hikaricp_connections_pending` | 70 |
| `hikaricp_connections_acquire_seconds_max` | 30.004 |
| `tomcat_threads_busy_threads` | 101 |
| `process_cpu_usage` | 61.33% |

### lost_update (20 VU에서 최대 5회씩, 동일 작성자의 20개 리뷰)

| 항목 | 값 |
| --- | ---: |
| 완료 요청 | 60 |
| 2xx | 0 |
| 5xx | 40 |
| 클라이언트 타임아웃 | 20 |
| p50 | 30,136.56ms |
| p95 | 59,999.83ms |
| 최대 | 59,999.95ms |

Prometheus 피크

| 지표 | 값 |
| --- | ---: |
| `hikaricp_connections_active` | 10 |
| `hikaricp_connections_pending` | 40 |
| `hikaricp_connections_timeout_total` (누적) | 131 |
| `hikaricp_connections_acquire_seconds_max` | 30.15 |

정합성 SQL

| 항목 | 값 |
| --- | ---: |
| 커밋·생성된 댓글 | 20 |
| 작성자 `allTime.reviewCommentCount` 증가분 | 5 |
| `lost_update_count` | 15 |
| 유실률 | 75.00% |
| 생성된 댓글 알림 | 0 |

원본 k6 요약은 응답 코드 `0`을 5xx에 포함했다. 실행 로그의 요청 타임아웃 20건을 분리했다.

### unlike_check (단일 사용자 좋아요 추가 → 취소 2회 토글)

| 항목 | 값 |
| --- | ---: |
| `like_active_after_toggle` | 0 (좋아요 취소 정상 반영) |
| `author_alltime_review_like_delta` | +1 |
| `actor_alltime_participated_like_delta` | +1 |

취소는 반영됐지만 점수는 그대로다. 좋아요 취소 시 `LikeRemoved` 이벤트가 없어 활동 점수가 차감되지 않는다.

### 앱 로그 에러 집계

| 에러 | 건수 |
| --- | ---: |
| `Connection is not available` | 423 |
| Redisson 락 대기 초과 | 130 |

### 원인

외부 트랜잭션이 풀의 커넥션 10개를 점유한 상태에서 `AFTER_COMMIT` 리스너도 새 커넥션을 기다렸다. 뒤이은 요청에서 Redisson 락 대기 초과와 커넥션 획득 타임아웃이 기록됐다. 작성자 통계는 `ranking_stats`를 잠금 없이 읽고 갱신한다. 유실률은 댓글 커밋 건수와 통계 증가분의 차이로 계산했다.

## 2. PR #10 변경 내용 (Transactional Outbox + Kafka Producer)

아웃박스는 이벤트를 비즈니스 트랜잭션에 함께 적재하고, 릴레이는 커밋된 행을 Kafka로 발행한다. `app.events.delivery-mode`의 기본값은 `in-process`다. PR #10은 발행 기반을 추가하며 도메인 호출부와 소비자 전환은 PR #11에서 진행한다.

### 컴포넌트

| 구성 | 역할 |
| --- | --- |
| `V6__create_outbox_events.sql` | `outbox_events` 테이블과 부분 인덱스 3개 |
| `OutboxEventPublisher` | `@Transactional(MANDATORY)`로 `PENDING` 행 적재. 원본 롤백 시 함께 롤백 |
| `OutboxPollingRelay` | `SELECT ... FOR UPDATE SKIP LOCKED`로 집어 Kafka 발행, 상태를 `PUBLISHED`/`FAILED`로 갱신 |
| `OutboxCleanupScheduler` | `BatchScheduleLock` 아래 보존 기간이 지난 `PUBLISHED`만 청크 삭제 |
| `KafkaTopicConfig` | 토픽 5종(`NewTopic`, 3파티션·복제 1) |
| `OutboxMetrics` | 대기 수·지연·발행 결과 커스텀 메트릭 |

### 테이블과 인덱스

`outbox_events`는 `event_id` 유니크와 상태(`PENDING`/`PUBLISHED`/`FAILED`), `attempt_count`, `next_attempt_at`, `last_error`, `published_at`을 가진다.

| 인덱스 | 컬럼 | 조건 |
| --- | --- | --- |
| `idx_outbox_events_pending` | `(next_attempt_at, created_at, id)` | `status = 'PENDING'` |
| `idx_outbox_events_pending_key` | `(topic, partition_key, created_at, id)` | `status = 'PENDING'` |
| `idx_outbox_events_published_at` | `(published_at)` | `status = 'PUBLISHED'` |

### 토픽과 이벤트 봉투

| 토픽 |
| --- |
| `deokhugam.book.events` |
| `deokhugam.review.events` |
| `deokhugam.notification.events` |
| `deokhugam.user-activity.events` |
| `deokhugam.storage.events` |

값은 `DomainEventEnvelope`(`eventId`, `eventType`, `occurredAt`, `aggregateType`, `aggregateId`, `payload`)를 Jackson 3 `ObjectMapper`로 직렬화한 JSON이다. 호출부가 파티션 키를 지정하며 릴레이는 `eventId`·`eventType`·`aggregateType`·`aggregateId` 헤더를 UTF-8로 붙인다.

### 릴레이

1. 재시도 시각이 지난 `PENDING`을 `next_attempt_at, created_at, id` 순으로 조회한다. 동일 토픽·키에 선행 `PENDING`이 있으면 대기한다. 트랜잭션마다 `FOR UPDATE SKIP LOCKED`로 행 하나를 선점한다.
2. `ProducerRecord`를 보내고 프로듀서가 발행 결과를 확정할 때까지 행 잠금을 유지한다. 기본 Kafka 시간 예산은 `max.block.ms` 3초와 `delivery.timeout.ms` 4.5초다.
3. 성공하면 `PUBLISHED`·`published_at`을 기록하고 `last_error`를 지운다.
4. 실패하면 `attempt_count`를 올리고 `last_error`를 최대 1,000자로 저장한다. 최대 시도에 도달하면 `FAILED`로 남긴다. 그 전에는 `min(60s, 1s * 2^(attempt-1))` 뒤에 재시도한다.

`SKIP LOCKED`는 여러 폴러가 같은 행을 동시에 선점하는 일을 막는다. DB 상태 반영 전 Kafka 발행이 완료되면 장애 복구 때 같은 `eventId`가 재발행될 수 있다. 소비자는 이 ID로 중복을 처리한다.

### 설정

| 키 | 기본값 | 의미 |
| --- | --- | --- |
| `spring.kafka.bootstrap-servers` | `localhost:9092` | 브로커 (`KAFKA_BOOTSTRAP_SERVERS`) |
| `spring.kafka.producer.acks` | `all` | 모든 ISR ack 확인 |
| `spring.kafka.producer.retries` | `3` | 프로듀서 재시도 |
| `spring.kafka.producer.properties.enable.idempotence` | `true` | 멱등 프로듀서 |
| `spring.kafka.producer.properties.max.block.ms` | `3000` | 메타데이터 및 버퍼 대기 예산 |
| `spring.kafka.producer.properties.delivery.timeout.ms` | `4500` | 전송·응답·프로듀서 재시도 예산 |
| `app.events.delivery-mode` | `in-process` | 전달 방식 (`EVENTS_DELIVERY_MODE`). PR #11에서 `outbox-kafka`로 전환 |
| `app.outbox.enabled` | `true` | 릴레이·정리 실행 여부 (`OUTBOX_RELAY_ENABLED`) |
| `app.outbox.poll-interval` | `200ms` | 폴링 주기 |
| `app.outbox.batch-size` | `100` | 한 폴링의 최대 처리 행 수 |
| `app.outbox.max-attempts` | `10` | 최대 발행 시도 |
| `app.outbox.retention` | `7d` | `PUBLISHED` 보존 기간 (`RETENTION_OUTBOX_EVENTS`) |

### 메트릭

| 지표 | 종류 | 의미 |
| --- | --- | --- |
| `deokhugam_outbox_pending_count` | Gauge | 미발행 대기 행 수 |
| `deokhugam_outbox_lag_seconds` | Gauge | 가장 오래된 `PENDING` 경과 초, 없으면 `0` |
| `deokhugam_outbox_publish_total{result=success\|fail\|dead}` | Counter | 발행 성공, 재시도 대기, 최종 실패 |

`outbox-kafka` 모드에서 15초마다 대기 수와 지연을 갱신한다. 스크레이프는 메모리에 저장한 최근 값을 읽는다. 집계 쿼리의 제한 시간은 2초이며 조회에 실패하면 직전 값을 유지한다.

### 검증

`OutboxRelayIntegrationTest`가 PostgreSQL + Redis + Kafka Testcontainers에서 다음을 확인한다.

| 시나리오 | 확인 |
| --- | --- |
| 원본 트랜잭션 롤백 | 도서·아웃박스 0건, Kafka 발행 0건 |
| 커밋 후 릴레이 | 파티션 키·헤더 4종·JSON payload 도착, DB `PUBLISHED`, `result=success` 증가 |
| 동시 폴링 2스레드 | 잠긴 키의 후속 이벤트는 대기하고 다른 키는 발행 |
| 발행 실패 | 지수 백오프, 최대 시도의 `FAILED` 전환, `last_error` 길이 제한 |
| Prometheus | 게이지 2종과 발행 결과 태그 3종 노출 |
| Kafka 설정 | 토픽 5개, 토픽당 3파티션, 복제 수 1, 멱등 프로듀서 설정 |
| 보존 정리 | 7d 경과 `PUBLISHED`만 삭제, 최근 `PUBLISHED`·`PENDING` 보존 |

## 3. PR #11 변경 내용 및 After k6 비교 (멱등 Consumer · Retry/DLQ · 5종 이벤트 전환)

### 주요 변경

| 구성 | 내용 |
| --- | --- |
| `V7__create_processed_events.sql` | `processed_events(event_id, consumer_group)` PK, `dead_letter_events(id, status, failed_at)`, `fk_popular_books_book ON DELETE CASCADE` 교체 |
| `IdempotentEventExecutor` | `INSERT ... ON CONFLICT DO NOTHING`과 비즈니스 핸들러를 단일 DB 트랜잭션으로 실행. 예외 시 함께 롤백, 중복 소비 시 `deokhugam_kafka_idempotency_duplicate_total{group}` 증가 |
| `KafkaConsumerConfig` · `AdminDlqController` | `AckMode.RECORD`, `DefaultErrorHandler` 재시도 후 `.DLT` 토픽 발행·`dead_letter_events` 기록·`deokhugam_kafka_dlq_total{topic}` 증가, `GET /api/admin/dlq`·`POST /api/admin/dlq/{id}/replay` (`ROLE_ADMIN`, `FAILED` 조건부 갱신으로 중복 재발행 방지) |
| 5종 이벤트 완전 전환 | 알림(`deokhugam-notification`), 활동 점수(`deokhugam-user-activity`, `targetUserId` 파티션 키 + `findByIdForUpdate` 행 락 + `LikeRemoved` 원 기간 차감), S3 썸네일 삭제(`deokhugam-storage`), 도서/인기 도서 정리(`deokhugam-popular-book`, `book → dashboard` import 0건), 리뷰 변경 이벤트 발행 |
| `OutboxPollingRelay` 파이프라이닝 | `(topic, partition_key)`별 선행 대기 행을 `SKIP LOCKED`로 배치 선점 → 비동기 전송 파이프라이닝 → 성공 일괄 `PUBLISHED` 갱신 + 연속 드레인 루프 (70초 기준 발행량 4,289건 → 56,152건) |
| 기본 전달 모드 | `app.events.delivery-mode=outbox-kafka` 기본값 전환 (`in-process` 롤백 스위치 유지) |

### Before vs After k6 비교 (`large` 시드, 동일 조건)

`coupling` (100 VU, 20초, 동일 작성자 20개 리뷰에 좋아요 50% + 댓글 50% 혼합)

| 항목 | Before (`in-process`) | After (`outbox-kafka`) |
| --- | ---: | ---: |
| 완료 요청 | 130 | 23,683 |
| 2xx / 4xx / 5xx | 0 / 130 / 0 | 23,683 / 0 / 0 |
| RPS | 4.33 | 1,179.34 |
| 평균 지연 (ms) | 5,095.11 | 84.49 |
| p50 / p95 / p99 (ms) | 5,138.55 / 5,153.83 / 5,158.44 | 59.86 / 234.90 / 414.78 |
| Hikari 커넥션 타임아웃 | 3 (후속 구간 누적 131) | 0 |
| `hikaricp_connections_acquire_seconds_max` | 30.004s | 0.243s |

`lost_update` (20 VU × 5회 = 100회 동시 댓글, 동일 작성자 20개 리뷰)

| 항목 | Before (`in-process`) | After (`outbox-kafka`) |
| --- | ---: | ---: |
| 완료 요청 (2xx / 5xx / 타임아웃) | 60 (0 / 40 / 20) | 100 (100 / 0 / 0) |
| p50 / p95 (ms) | 30,136.56 / 59,999.83 | 25.60 / 164.22 |
| 커밋·생성된 댓글 | 20 | 100 |
| 작성자 `allTime.reviewCommentCount` 증가분 | 5 | 100 |
| `lost_update_count` (유실률) | 15 (75.00%) | 0 (0.00%) |
| 생성된 댓글 알림 | 0 | 100 |

`unlike_check` (단일 사용자 좋아요 추가 → 취소 2회 토글)

| 항목 | Before (`in-process`) | After (`outbox-kafka`) |
| --- | ---: | ---: |
| `like_active_after_toggle` | 0 | 0 |
| `author_alltime_review_like_delta` | +1 | 0 |
| `actor_alltime_participated_like_delta` | +1 | 0 |

### 브로커 중단·복구 무유실 및 멱등·DLQ 검증

로컬 Kafka 컨테이너(`deokhugam-v2-kafka-1`)를 강제 중지한 상태에서 댓글 생성 10건을 호출한 뒤 재기동해 복구를 측정했다.

| 단계 | 관측 결과 |
| --- | --- |
| 브로커 중지 중 `POST /api/comments` 10건 | 10/10 `201 Created` (쓰기 API 무중단) |
| 중지 중 `outbox_events` 상태 | `PENDING` 40건 안전 적재 (리뷰 10 + 알림 10 + 활동 점수 actor/author 20) |
| 브로커 재기동 후 복구 | **4초 만에 `PENDING` 0건 / `PUBLISHED` 40건** |
| 소비 완료 검증 | `deokhugam-notification` 10건, `deokhugam-user-activity` 20건, 알림 10/10건 무유실 |

중복 소비·DLQ 재처리는 `OutboxKafkaEdaIntegrationTest`(PostgreSQL + Redis + Kafka Testcontainers)에서 다음을 검증했다.

| 시나리오 | 검증 결과 |
| --- | --- |
| 동일 `eventId` 2회 전송 | 비즈니스 핸들러 1회만 실행, `deokhugam_kafka_idempotency_duplicate_total{group}` +1 |
| 소비 실패 주입 → Retry → `.DLT` | `.DLT` 토픽 전송, `dead_letter_events(FAILED)` 저장, `deokhugam_kafka_dlq_total` +1 |
| ADMIN DLQ 조회·재발행 | 일반 USER `403`, ADMIN `GET /api/admin/dlq` `200`, `POST /api/admin/dlq/{id}/replay` `200` 후 재처리 완료 및 `REPLAYED` 전환 |
| 도서 삭제 및 역의존 제거 | `PopularBookKafkaConsumer` 인기 도서 정리, `StorageCleanupKafkaConsumer` 썸네일 삭제, `book` 패키지 내 `dashboard` import 0건 |

### 남은 주의사항

- 단일 `partition_key`에 대량 버스트가 집중되면 순서 보장을 위해 해당 키는 직렬 처리되므로 소비 완료까지 수십 초 이상 지연될 수 있다(20초 100 VU 버스트 이후에도 적체 0건까지 최종 드레인 확인).
- `app.events.delivery-mode` 전환은 기존 `PENDING` 아웃박스가 비워진 상태에서 수행해야 한다.
- DLQ 재발행은 원본 토픽의 끝에 추가되므로 순서에 민감한 이벤트는 재발행 전 후속 이벤트 상태를 확인해야 한다.

### 재현

1. `cp -n .env.example .env`와 `docker compose -f compose.yaml -f compose.v2.yaml up -d --wait postgres redis kafka`를 실행한다. `./gradlew bootRun`으로 앱을 기동해 Flyway `V1`~`V8`을 적용한다.
2. 앱을 종료하고 `./perf/seed/run-seed.sh large`, `FORCE=true ./perf/scripts/prepare-event-coupling.sh`를 실행한다.
3. `./gradlew --no-daemon bootJar` 후 `EVENTS_DELIVERY_MODE=outbox-kafka`로 앱을 다시 기동한다.
4. `WAIT_ASYNC_SEC=15 ./perf/scripts/run-event-coupling.sh after`로 k6 3종 시나리오와 정합성 SQL을 실행하고, 종료 후 `RESET_ONLY=true ./perf/scripts/run-event-coupling.sh reset`으로 원복한다.

### 발행 실패 행 재처리

`deokhugam_outbox_failed_count`로 발행을 포기한 행의 수를 확인한다. 원인을 해결한 뒤 관리자 토큰으로 `POST /api/admin/dlq/outbox/{id}/replay` 또는 `POST /api/admin/dlq/outbox/replay`를 호출한다. 응답은 `PENDING`으로 되돌린 행 수이며, 릴레이가 기존 이벤트 ID로 발행을 다시 시도한다.
