-- 멱등 소비: 컨슈머 그룹별로 처리한 이벤트를 기록해 같은 eventId가 다시 와도 핸들러를 한 번만 돌린다
create table processed_events (
    event_id uuid not null,
    consumer_group varchar(100) not null,
    processed_at timestamp(6) with time zone not null default now(),
    constraint pk_processed_events primary key (event_id, consumer_group)
);

-- 재시도를 다 써서 .DLT로 보낸 이벤트를 기록한다. ADMIN이 조회하고 원본 토픽으로 재발행한다
create table dead_letter_events (
    id uuid not null,
    event_id uuid,
    consumer_group varchar(100) not null,
    original_topic varchar(128) not null,
    dlt_topic varchar(128) not null,
    partition_key varchar(128),
    event_type varchar(100),
    payload text not null,
    error_message varchar(1000),
    status varchar(20) not null,
    failed_at timestamp(6) with time zone not null default now(),
    replayed_at timestamp(6) with time zone,
    constraint pk_dead_letter_events primary key (id),
    constraint ck_dead_letter_events_status check (status in ('FAILED', 'REPLAYED'))
);

create index idx_dead_letter_events_status_failed_at
    on dead_letter_events (status, failed_at desc);

-- 도서가 지워질 때 인기 도서 행은 DB가 함께 지운다. book 도메인이 dashboard를 동기로 부르지 않게 한다
alter table popular_books drop constraint fk_popular_books_book;

alter table popular_books
    add constraint fk_popular_books_book foreign key (book_id) references books (id) on delete cascade;
