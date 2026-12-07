-- v1.0 초기 스키마 (엔티티·유니크 제약·조회 및 부분 인덱스)

create table users (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone,
    deleted_at timestamp(6) with time zone,
    name varchar(20) not null,
    email varchar(255) not null,
    password varchar(255) not null,
    ranking_stats text,
    daily_score bigint not null default 0,
    weekly_score bigint not null default 0,
    monthly_score bigint not null default 0,
    all_time_score bigint not null default 0,
    ranking_published_on date,
    constraint pk_users primary key (id),
    constraint uk_users_email unique (email)
);

create table books (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone,
    deleted_at timestamp(6) with time zone,
    title varchar(255) not null,
    author varchar(255) not null,
    description text not null,
    publisher varchar(255) not null,
    published_date date not null,
    isbn varchar(13),
    thumbnail_url varchar(2048),
    review_count integer not null default 0,
    rating_sum bigint not null default 0,
    rating double precision not null default 0,
    version bigint not null default 0,
    constraint pk_books primary key (id),
    constraint uk_books_isbn unique (isbn)
);

create table reviews (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone,
    deleted_at timestamp(6) with time zone,
    rating integer not null,
    content varchar(255) not null,
    like_count integer not null default 0,
    comment_count integer not null default 0,
    user_id uuid not null,
    book_id uuid not null,
    constraint pk_reviews primary key (id),
    constraint fk_reviews_user foreign key (user_id) references users (id),
    constraint fk_reviews_book foreign key (book_id) references books (id)
);

create index idx_reviews_created_at_id
    on reviews (created_at desc, id desc)
    where deleted_at is null;
create index idx_reviews_book_created_at_id
    on reviews (book_id, created_at desc, id desc);
create index idx_reviews_user_created_at_id
    on reviews (user_id, created_at desc, id desc);
create index idx_reviews_rating_created_at_id
    on reviews (rating desc, created_at desc, id desc)
    where deleted_at is null;

create table review_likes (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone,
    review_id uuid not null,
    user_id uuid not null,
    liked boolean not null default true,
    constraint pk_review_likes primary key (id),
    constraint uk_review_likes_review_user unique (review_id, user_id),
    constraint fk_review_likes_review foreign key (review_id) references reviews (id),
    constraint fk_review_likes_user foreign key (user_id) references users (id)
);

create index idx_review_likes_user_id on review_likes (user_id);

create table comments (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone,
    deleted_at timestamp(6) with time zone,
    review_id uuid,
    user_id uuid,
    content varchar(255),
    constraint pk_comments primary key (id),
    constraint fk_comments_review foreign key (review_id) references reviews (id),
    constraint fk_comments_user foreign key (user_id) references users (id)
);

create index idx_comments_review_id_created_at on comments (review_id, created_at);
create index idx_comments_user_id on comments (user_id);

create table notifications (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone,
    deleted_at timestamp(6) with time zone,
    user_id uuid not null,
    review_id uuid not null,
    review_content varchar(255),
    type varchar(255) not null,
    message varchar(255) not null,
    confirmed boolean not null default false,
    confirmed_at timestamp(6) with time zone,
    constraint pk_notifications primary key (id),
    constraint fk_notifications_user foreign key (user_id) references users (id),
    constraint fk_notifications_review foreign key (review_id) references reviews (id)
);

create index idx_notifications_user_created_at_id
    on notifications (user_id, created_at desc, id desc);
create index idx_notifications_review_id on notifications (review_id);
create index idx_notifications_confirmed_at
    on notifications (confirmed_at)
    where confirmed = true;

create table popular_books (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    book_id uuid not null,
    period varchar(255) not null,
    base_date date not null,
    review_count bigint not null,
    average_rating double precision not null,
    score double precision not null,
    rank bigint not null,
    constraint pk_popular_books primary key (id),
    constraint uk_popular_books_period_base_date_book unique (period, base_date, book_id),
    constraint fk_popular_books_book foreign key (book_id) references books (id)
);

create index idx_popular_books_book_id on popular_books (book_id);

create table popular_reviews (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    review_id uuid not null,
    period varchar(20) not null,
    rank bigint not null,
    score double precision not null,
    like_count bigint not null,
    comment_count bigint not null,
    constraint pk_popular_reviews primary key (id)
);

create index idx_popular_reviews_period_rank on popular_reviews (period, rank);
