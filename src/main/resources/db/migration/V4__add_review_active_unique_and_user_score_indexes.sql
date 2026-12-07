-- 같은 사용자가 같은 도서에 활성 리뷰를 두 개 이상 가질 수 없다 (논리 삭제된 리뷰는 제외)
create unique index uk_reviews_user_book_active
    on reviews (user_id, book_id)
    where deleted_at is null;

-- 좋아요 토글 낙관적 락 전략용 버전
alter table reviews add column version bigint not null default 0;

-- 파워 유저 조회: 공개 기준일 + 점수 내림차순, 동점은 가입 순. 역방향 스캔으로 반대 정렬도 처리한다
create index idx_users_ranking_daily
    on users (ranking_published_on, daily_score desc, created_at, id)
    where deleted_at is null;

create index idx_users_ranking_weekly
    on users (ranking_published_on, weekly_score desc, created_at, id)
    where deleted_at is null;

create index idx_users_ranking_monthly
    on users (ranking_published_on, monthly_score desc, created_at, id)
    where deleted_at is null;

create index idx_users_ranking_all_time
    on users (ranking_published_on, all_time_score desc, created_at, id)
    where deleted_at is null;
