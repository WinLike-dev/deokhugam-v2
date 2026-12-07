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

After k6 비교(처리량·지연·커넥션 풀 회복)는 Consumer 전환을 마치는 PR #11에서 같은 조건으로 추가한다.
