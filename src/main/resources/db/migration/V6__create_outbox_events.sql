-- 트랜잭션 아웃박스: 비즈니스 트랜잭션과 함께 PENDING으로 적재하고 릴레이가 Kafka로 발행한다
create table outbox_events (
    id uuid not null,
    event_id uuid not null,
    aggregate_type varchar(64) not null,
    aggregate_id varchar(128) not null,
    event_type varchar(100) not null,
    topic varchar(128) not null,
    partition_key varchar(128) not null,
    payload text not null,
    status varchar(20) not null,
    attempt_count integer not null default 0,
    next_attempt_at timestamp(6) with time zone not null default now(),
    last_error varchar(1000),
    created_at timestamp(6) with time zone not null,
    published_at timestamp(6) with time zone,
    constraint pk_outbox_events primary key (id),
    constraint uk_outbox_events_event_id unique (event_id),
    constraint ck_outbox_events_status check (status in ('PENDING', 'PUBLISHED', 'FAILED')),
    constraint ck_outbox_events_attempt_count check (attempt_count >= 0),
    constraint ck_outbox_events_published_at check ((status = 'PUBLISHED') = (published_at is not null))
);

create index idx_outbox_events_pending
    on outbox_events (next_attempt_at, created_at, id)
    where status = 'PENDING';

-- 같은 토픽과 키에서 앞선 미발행 이벤트를 찾는다.
create index idx_outbox_events_pending_key
    on outbox_events (topic, partition_key, created_at, id)
    where status = 'PENDING';

-- 보존 정리는 발행 완료 행만 지운다
create index idx_outbox_events_published_at
    on outbox_events (published_at)
    where status = 'PUBLISHED';
