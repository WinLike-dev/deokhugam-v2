#!/usr/bin/env bash
set -euo pipefail

# 사용법: ./perf/seed/run-seed.sh [smoke|medium|large]
PROFILE="${1:-smoke}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"

if [[ -f "$ROOT_DIR/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$ROOT_DIR/.env"
  set +a
fi

POSTGRES_DB="${POSTGRES_DB:-deokhugam}"
POSTGRES_USER="${POSTGRES_USER:-deokhugam}"
POSTGRES_CONTAINER="${POSTGRES_CONTAINER:-$(docker compose -f "$ROOT_DIR/compose.yaml" ps -q postgres)}"

if [[ -z "$POSTGRES_CONTAINER" ]]; then
  echo "PostgreSQL 컨테이너가 실행 중이지 않습니다. 먼저 'docker compose up -d'를 실행하세요." >&2
  exit 1
fi

case "$PROFILE" in
  smoke)
    USERS=100; BOOKS=100; REVIEWS=300; LIKES=600; COMMENTS=300; WITHDRAWN=20
    ;;
  medium)
    USERS=10000; BOOKS=10000; REVIEWS=50000; LIKES=100000; COMMENTS=50000; WITHDRAWN=500
    ;;
  large)
    USERS=50000; BOOKS=50000; REVIEWS=200000; LIKES=400000; COMMENTS=200000; WITHDRAWN=1000
    ;;
  *)
    echo "지원하지 않는 프로파일입니다: $PROFILE (smoke | medium | large)" >&2
    exit 1
    ;;
esac

echo "[seed] profile=$PROFILE (users=$USERS, books=$BOOKS, reviews=$REVIEWS, likes=$LIKES, comments=$COMMENTS, withdrawn=$WITHDRAWN)"

docker exec -i "$POSTGRES_CONTAINER" psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
  -v users_count="$USERS" \
  -v books_count="$BOOKS" \
  -v reviews_count="$REVIEWS" \
  -v likes_count="$LIKES" \
  -v comments_count="$COMMENTS" \
  -v withdrawn_count="$WITHDRAWN" \
  < "$SCRIPT_DIR/seed.sql"

# k6 스크립트에서 재사용할 핫 도서/리뷰/사용자 ID 목록을 targets.json으로 추출
docker exec -i "$POSTGRES_CONTAINER" psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -t -A << 'SQL' > "$SCRIPT_DIR/targets.json"
select json_build_object(
    'hotBookIds', (
        select coalesce(json_agg(id), '[]'::json)
        from (select id from books where deleted_at is null order by review_count desc, id limit 100) b
    ),
    'hotReviewIds', (
        select coalesce(json_agg(id), '[]'::json)
        from (select id from reviews where deleted_at is null order by like_count desc, comment_count desc, id limit 100) r
    ),
    'userIds', (
        select coalesce(json_agg(id), '[]'::json)
        from (select id from users where deleted_at is null order by all_time_score desc, id limit 200) u
    ),
    'keywords', json_build_array(
        '자바프로그래밍', '스프링부트', '데이터베이스설계', '분산시스템', '도메인주도개발',
        '자바 프로그래밍', '스프링 부트', '데이터베이스 설계', '트래픽 병목', '성능 튜닝'
    )
);
SQL

echo "[seed] 완료 -> $SCRIPT_DIR/targets.json 생성"
docker exec -i "$POSTGRES_CONTAINER" psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "
select 'users' as table_name, count(*) from users
union all select 'books', count(*) from books
union all select 'reviews', count(*) from reviews
union all select 'review_likes', count(*) from review_likes
union all select 'comments', count(*) from comments
union all select 'popular_books', count(*) from popular_books
union all select 'popular_reviews', count(*) from popular_reviews;
"
