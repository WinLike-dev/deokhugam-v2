-- 로컬 성능 측정용 시드 데이터 생성 스크립트
-- 실행 예: psql -v users_count=50000 -v books_count=50000 -v reviews_count=200000 -v likes_count=400000 -v comments_count=200000 -v withdrawn_count=1000 -f perf/seed/seed.sql

\set ON_ERROR_STOP on

begin;

truncate table popular_reviews, popular_books, notifications, comments, review_likes, reviews, books, users restart identity cascade;

-- 1. 사용자 생성 (활성 사용자 + 탈퇴 유예 만료 사용자)
with params as (
    select
        :users_count::int as total_users,
        :withdrawn_count::int as withdrawn_users,
        (now() at time zone 'Asia/Seoul')::date as today,
        ((now() at time zone 'Asia/Seoul')::date - 1) as yesterday,
        date_trunc('week', (now() at time zone 'Asia/Seoul')::date)::date as this_week,
        (date_trunc('week', (now() at time zone 'Asia/Seoul')::date)::date - 7) as prev_week,
        date_trunc('month', (now() at time zone 'Asia/Seoul')::date)::date as this_month,
        (date_trunc('month', (now() at time zone 'Asia/Seoul')::date) - interval '1 month')::date as prev_month
),
generated as (
    select
        g,
        p.*,
        (g > p.total_users - p.withdrawn_users) as is_withdrawn,
        (g % 20) as d_rl,
        (g % 10) as d_rc,
        (g % 15) as d_pl,
        (g % 8) as d_pc,
        ((g * 3) % 80) as w_rl,
        ((g * 2) % 40) as w_rc,
        ((g * 5) % 60) as w_pl,
        ((g * 3) % 30) as w_pc,
        ((g * 7) % 200) as m_rl,
        ((g * 5) % 100) as m_rc,
        ((g * 11) % 150) as m_pl,
        ((g * 7) % 80) as m_pc
    from generate_series(1, :users_count) as g
    cross join params p
)
insert into users (
    id, created_at, updated_at, deleted_at, name, email, password,
    ranking_stats, daily_score, weekly_score, monthly_score, all_time_score, ranking_published_on
)
select
    md5('seed-user-' || g)::uuid,
    now() - ((g % 365) || ' days')::interval - ((g % 86400) || ' seconds')::interval,
    now(),
    case when is_withdrawn then now() - interval '10 days' else null end,
    '독자' || g,
    'seed-user-' || g || '@deokhugam.local',
    '$argon2id$v=19$m=19456,t=2,p=1$c2VlZHNhbHQxMjM0NTY3OA$0000000000000000000000000000000000000000000',
    case
        when is_withdrawn then null
        else jsonb_build_object(
            'current', jsonb_build_object(
                'daily', jsonb_build_object('date', today, 'metrics', jsonb_build_object('reviewLikeCount', 0, 'reviewCommentCount', 0, 'participatedLikeCount', 0, 'participatedCommentCount', 0)),
                'weekly', jsonb_build_object('week', this_week, 'metrics', jsonb_build_object('reviewLikeCount', d_rl, 'reviewCommentCount', d_rc, 'participatedLikeCount', d_pl, 'participatedCommentCount', d_pc)),
                'monthly', jsonb_build_object('month', this_month, 'metrics', jsonb_build_object('reviewLikeCount', w_rl, 'reviewCommentCount', w_rc, 'participatedLikeCount', w_pl, 'participatedCommentCount', w_pc)),
                'allTime', jsonb_build_object('metrics', jsonb_build_object('reviewLikeCount', m_rl, 'reviewCommentCount', m_rc, 'participatedLikeCount', m_pl, 'participatedCommentCount', m_pc))
            ),
            'published', jsonb_build_object(
                'daily', jsonb_build_object('date', yesterday, 'metrics', jsonb_build_object('reviewLikeCount', d_rl, 'reviewCommentCount', d_rc, 'participatedLikeCount', d_pl, 'participatedCommentCount', d_pc)),
                'weekly', jsonb_build_object('week', prev_week, 'metrics', jsonb_build_object('reviewLikeCount', w_rl, 'reviewCommentCount', w_rc, 'participatedLikeCount', w_pl, 'participatedCommentCount', w_pc)),
                'monthly', jsonb_build_object('month', prev_month, 'metrics', jsonb_build_object('reviewLikeCount', m_rl, 'reviewCommentCount', m_rc, 'participatedLikeCount', m_pl, 'participatedCommentCount', m_pc)),
                'allTime', jsonb_build_object('metrics', jsonb_build_object('reviewLikeCount', m_rl, 'reviewCommentCount', m_rc, 'participatedLikeCount', m_pl, 'participatedCommentCount', m_pc))
            ),
            'lastPublished', today
        )::text
    end,
    case when is_withdrawn then 0 else d_rl * 15 + d_rc * 35 + d_pl * 20 + d_pc * 30 end,
    case when is_withdrawn then 0 else w_rl * 15 + w_rc * 35 + w_pl * 20 + w_pc * 30 end,
    case when is_withdrawn then 0 else m_rl * 15 + m_rc * 35 + m_pl * 20 + m_pc * 30 end,
    case when is_withdrawn then 0 else m_rl * 15 + m_rc * 35 + m_pl * 20 + m_pc * 30 end,
    case when is_withdrawn then null else today end
from generated;

-- 2. 도서 생성 (한국어 복합명사·설명·유효한 ISBN-13 체크섬 포함)
with vocab as (
    select
        array[
            '자바프로그래밍', '스프링부트', '데이터베이스설계', '분산시스템', '도메인주도개발',
            '알고리즘문제해결', '클린아키텍처', '네트워크입문', '운영체제핵심', '리팩터링실전',
            '가상면접사례', '대규모트래픽처리', '마이크로서비스패턴', '검색엔진구축', '카프카실전가이드',
            '레디스운영전략', '컨테이너인프라', '객체지향설계', '성능최적화노트', '테스트주도개발'
        ] as subjects,
        array[
            '완전정복', '실전가이드', '핵심원리', '입문서', '심화편',
            '아키텍처', '핸드북', '설계와구현', '트러블슈팅', '바이블'
        ] as suffixes,
        array[
            '김영한', '조영호', '최범균', '이동욱', '박재호',
            '이일민', '정인용', '한승수', '강대명', '송재하'
        ] as authors,
        array[
            '인사이트', '위키북스', '한빛미디어', '에이콘출판', '길벗',
            '제이펍', '이지스퍼블리싱', '영진닷컴', '프리렉', '비제이퍼블릭'
        ] as publishers
),
raw_books as (
    select
        g,
        lpad(g::text, 7, '0') as seq7,
        v.subjects[1 + ((g - 1) % array_length(v.subjects, 1))] as subj,
        v.suffixes[1 + (((g - 1) / 20) % array_length(v.suffixes, 1))] as suff,
        v.authors[1 + ((g - 1) % array_length(v.authors, 1))] as author_name,
        v.publishers[1 + (((g - 1) / 3) % array_length(v.publishers, 1))] as pub_name
    from generate_series(1, :books_count) as g
    cross join vocab v
)
insert into books (
    id, created_at, updated_at, deleted_at, title, author, description, publisher,
    published_date, isbn, thumbnail_url, review_count, rating_sum, rating, version
)
select
    md5('seed-book-' || g)::uuid,
    now() - ((g % 1800) || ' days')::interval - ((g % 86400) || ' seconds')::interval,
    now(),
    null,
    subj || ' ' || suff || ' ' || g || '판',
    author_name,
    subj || '의 구조와 실무 적용 사례를 다루며 ' || pub_name || ' 개발자를 위한 성능 튜닝과 장애 대응 전략을 정리한 도서입니다.',
    pub_name,
    date '2015-01-01' + (g % 3650),
    '97889' || seq7 || (
        (10 - ((
            71
            + substr(seq7, 1, 1)::int * 3
            + substr(seq7, 2, 1)::int * 1
            + substr(seq7, 3, 1)::int * 3
            + substr(seq7, 4, 1)::int * 1
            + substr(seq7, 5, 1)::int * 3
            + substr(seq7, 6, 1)::int * 1
            + substr(seq7, 7, 1)::int * 3
        ) % 10)) % 10
    )::text,
    null,
    0,
    0,
    0,
    0
from raw_books;

-- 3. 리뷰 생성 (상위 100권 핫 도서에 20% 집중, (user_id, book_id) 중복 방지)
with cfg as (
    select
        greatest(:users_count::int - :withdrawn_count::int, 1) as active_users,
        :books_count::int as total_books,
        least(:books_count::int, 100) as hot_books,
        :reviews_count::int as total_reviews,
        (:reviews_count::int / 5) as hot_reviews
),
pairs as (
    select distinct on (user_idx, book_idx)
        g,
        user_idx,
        book_idx
    from (
        select
            g,
            case
                when g <= c.hot_reviews then ((g - 1) % c.hot_books) + 1
                else ((g - 1) % c.total_books) + 1
            end as book_idx,
            case
                when g <= c.hot_reviews then (((g - 1) / c.hot_books) % c.active_users) + 1
                else ((((g - 1) / c.total_books) * 7919 + ((g - 1) % c.total_books) * 31 + 17) % c.active_users) + 1
            end as user_idx
        from generate_series(1, :reviews_count) as g
        cross join cfg c
    ) s
    order by user_idx, book_idx, g
)
insert into reviews (
    id, created_at, updated_at, deleted_at, rating, content, like_count, comment_count, user_id, book_id
)
select
    md5('seed-review-' || g)::uuid,
    now() - ((g % 90) || ' days')::interval - ((g % 86400) || ' seconds')::interval,
    now(),
    null,
    1 + (g % 5),
    case (g % 5)
        when 0 then '실무 트래픽 병목을 진단하고 캐싱 전략을 세우는 데 큰 도움이 되었습니다.'
        when 1 then '자바프로그래밍과 스프링부트 아키텍처 개념이 명확하게 정리되어 있습니다.'
        when 2 then '데이터베이스설계 인덱스와 실행 계획 분석 예제가 아주 유익했습니다.'
        when 3 then '분산시스템 동시성 제어와 메시징 처리 패턴을 이해하기 좋습니다.'
        else '도메인주도개발과 리팩터링실전 사례 덕분에 코드 구조가 깔끔해졌습니다.'
    end,
    0,
    0,
    md5('seed-user-' || user_idx)::uuid,
    md5('seed-book-' || book_idx)::uuid
from pairs;

-- 4. 리뷰 좋아요 생성 (상위 100개 핫 리뷰에 집중)
with review_pool as (
    select id, row_number() over (order by created_at desc, id) as rn
    from reviews
),
rc as (
    select
        count(*)::int as actual_reviews,
        least(count(*)::int, 100) as hot_reviews,
        greatest(:users_count::int - :withdrawn_count::int, 1) as active_users,
        (:likes_count::int / 4) as hot_likes
    from review_pool
)
insert into review_likes (id, created_at, updated_at, review_id, user_id, liked)
select
    md5('seed-like-' || g)::uuid,
    now() - ((g % 30) || ' days')::interval - ((g % 86400) || ' seconds')::interval,
    now(),
    rp.id,
    md5('seed-user-' || (
        case
            when g <= rc.hot_likes then (((g - 1) / rc.hot_reviews) % rc.active_users) + 1
            else ((((g - 1) / greatest(rc.actual_reviews, 1)) * 104729 + g) % rc.active_users) + 1
        end
    ))::uuid,
    true
from generate_series(1, :likes_count) as g
cross join rc
join review_pool rp
    on rp.rn = case
        when g <= rc.hot_likes then ((g - 1) % rc.hot_reviews) + 1
        else ((g - 1) % rc.actual_reviews) + 1
    end
on conflict (review_id, user_id) do nothing;

-- 5. 댓글 생성
with review_pool as (
    select id, row_number() over (order by created_at desc, id) as rn
    from reviews
),
rc as (
    select
        count(*)::int as actual_reviews,
        least(count(*)::int, 100) as hot_reviews,
        greatest(:users_count::int - :withdrawn_count::int, 1) as active_users,
        (:comments_count::int / 4) as hot_comments
    from review_pool
)
insert into comments (id, created_at, updated_at, deleted_at, review_id, user_id, content)
select
    md5('seed-comment-' || g)::uuid,
    now() - ((g % 30) || ' days')::interval - ((g % 86400) || ' seconds')::interval,
    now(),
    null,
    rp.id,
    md5('seed-user-' || (((g * 13) % rc.active_users) + 1))::uuid,
    '공감합니다. 정리해 주신 핵심 포인트가 실무에 바로 적용되네요 #' || g
from generate_series(1, :comments_count) as g
cross join rc
join review_pool rp
    on rp.rn = case
        when g <= rc.hot_comments then ((g - 1) % rc.hot_reviews) + 1
        else ((g - 1) % rc.actual_reviews) + 1
    end;

-- 6. 리뷰 좋아요/댓글 카운트 및 도서 평점 집계 동기화
update reviews r
set like_count = coalesce(l.cnt, 0)
from (
    select review_id, count(*)::int as cnt
    from review_likes
    where liked = true
    group by review_id
) l
where r.id = l.review_id;

update reviews r
set comment_count = coalesce(c.cnt, 0)
from (
    select review_id, count(*)::int as cnt
    from comments
    where deleted_at is null
    group by review_id
) c
where r.id = c.review_id;

update books b
set
    review_count = s.cnt,
    rating_sum = s.rating_sum,
    rating = s.avg_rating
from (
    select
        book_id,
        count(*)::int as cnt,
        sum(rating)::bigint as rating_sum,
        avg(rating)::double precision as avg_rating
    from reviews
    where deleted_at is null
    group by book_id
) s
where b.id = s.book_id;

-- 7. 인기 도서 / 인기 리뷰 스냅샷 채우기 (4개 기간 x 상위 20건)
with periods(period) as (
    values ('DAILY'), ('WEEKLY'), ('MONTHLY'), ('ALL_TIME')
),
top_books as (
    select
        id as book_id,
        review_count::bigint as review_count,
        rating as average_rating,
        (review_count * 0.4 + rating * 0.6) as score,
        row_number() over (order by (review_count * 0.4 + rating * 0.6) desc, id) as rnk
    from books
    where deleted_at is null and review_count > 0
    order by score desc, id
    limit 20
)
insert into popular_books (id, created_at, book_id, period, base_date, review_count, average_rating, score, rank)
select
    md5('seed-pop-book-' || p.period || '-' || tb.rnk)::uuid,
    now(),
    tb.book_id,
    p.period,
    (now() at time zone 'Asia/Seoul')::date,
    tb.review_count,
    tb.average_rating,
    tb.score,
    tb.rnk
from periods p
cross join top_books tb;

with periods(period) as (
    values ('DAILY'), ('WEEKLY'), ('MONTHLY'), ('ALL_TIME')
),
top_reviews as (
    select
        id as review_id,
        like_count::bigint as like_count,
        comment_count::bigint as comment_count,
        round((like_count * 0.3 + comment_count * 0.7)::numeric, 1)::double precision as score,
        row_number() over (order by (like_count * 0.3 + comment_count * 0.7) desc, id) as rnk
    from reviews
    where deleted_at is null and (like_count > 0 or comment_count > 0)
    order by score desc, id
    limit 20
)
insert into popular_reviews (id, created_at, review_id, period, rank, score, like_count, comment_count)
select
    md5('seed-pop-review-' || p.period || '-' || tr.rnk)::uuid,
    now(),
    tr.review_id,
    p.period,
    tr.rnk,
    tr.score,
    tr.like_count,
    tr.comment_count
from periods p
cross join top_reviews tr;

commit;

analyze users;
analyze books;
analyze reviews;
analyze review_likes;
analyze comments;
analyze popular_books;
analyze popular_reviews;
