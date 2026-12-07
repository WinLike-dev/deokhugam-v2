#!/usr/bin/env bash
set -euo pipefail

# 사용법: ./perf/scripts/run-lock-contention.sh <label>
# 대상 상태를 원복한 뒤 리뷰 작성 경합과 좋아요 경합을 차례로 실행하고, 지표와 정합성 결과를 남긴다.
# RESET_ONLY=true면 원복만 하고 끝낸다 (측정을 마친 뒤 시드 상태로 되돌릴 때)
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
LABEL="${1:?label이 필요합니다}"
TARGETS="${CONTENTION_TARGETS:-perf/results/lock-contention-targets.json}"
OUT_DIR="${OUT_DIR:-perf/results}"
POSTGRES_CONTAINER="${POSTGRES_CONTAINER:-$(docker compose -f compose.yaml ps -q postgres)}"
REDIS_CONTAINER="${REDIS_CONTAINER:-$(docker compose -f compose.v2.yaml ps -q redis)}"
out="$OUT_DIR/lock-$LABEL"

field() {
  python3 -c 'import json,sys; t=json.load(open(sys.argv[1])); print(t[sys.argv[2]])' "$TARGETS" "$1"
}
ids() {
  python3 -c 'import json,sys; t=json.load(open(sys.argv[1])); print(",".join(u["id"] for u in t[sys.argv[2]]))' \
    "$TARGETS" "$1"
}
psql_run() {
  docker exec -i "$POSTGRES_CONTAINER" psql -X -q -U "${POSTGRES_USER:-deokhugam}" \
    -d "${POSTGRES_DB:-deokhugam}" -At -v ON_ERROR_STOP=1 \
    -v book_id="$book_id" -v review_id="$review_id" -v author_id="$author_id" \
    -v review_users="{$review_users}" -v dup_user="$dup_user" -v like_users="{$like_users}" "$@"
}

book_id=$(field bookId)
review_id=$(field reviewId)
author_id=$(field reviewAuthorId)
review_users=$(ids reviewUsers)
like_users=$(ids likeUsers)
dup_user="${review_users##*,}"

# 측정 전 상태 원복: 대상 도서의 테스트 리뷰, 대상 리뷰의 테스트 좋아요와 알림, 집계 컬럼과 사용자 점수
psql_run << 'SQL'
begin;
delete from reviews where book_id = :'book_id' and user_id = any(:'review_users'::uuid[]);
delete from review_likes where review_id = :'review_id' and user_id = any(:'like_users'::uuid[]);
delete from notifications where review_id = :'review_id';
update books b set review_count = s.review_count, rating_sum = s.rating_sum, rating = s.rating,
    version = s.version, updated_at = s.updated_at
from perf_backup.books s where b.id = s.id;
update reviews r set like_count = s.like_count, updated_at = s.updated_at
from perf_backup.reviews s where r.id = s.id;
update users u set updated_at = s.updated_at, ranking_stats = s.ranking_stats,
    daily_score = s.daily_score, weekly_score = s.weekly_score, monthly_score = s.monthly_score,
    all_time_score = s.all_time_score, ranking_published_on = s.ranking_published_on
from perf_backup.users s where u.id = s.id;
commit;
SQL
docker exec "$REDIS_CONTAINER" redis-cli DEL "cache:book:detail:$book_id" > /dev/null
if [[ "${RESET_ONLY:-false}" == "true" ]]; then
  echo "[reset] book=$book_id review=$review_id"
  exit 0
fi

pgstat() {
  psql_run -c "select xact_commit, xact_rollback, deadlocks from pg_stat_database where datname = current_database()"
}

sampler=
cleanup() {
  if [[ -n "$sampler" ]]; then
    kill "$sampler" 2>/dev/null || true
    wait "$sampler" 2>/dev/null || true
  fi
}
trap cleanup EXIT

pgstat > "$out.pg-before"
python3 perf/scripts/sample-prometheus.py "$out.metrics" 0.25 &
sampler=$!
sleep 1

for mode in review like; do
  date +%s.%N > "$out.$mode.start"
  MODE="$mode" LABEL="$LABEL" CONTENTION_TARGETS="$PWD/$TARGETS" SUMMARY_JSON="$out.$mode.json" \
    k6 run perf/k6/02-review-write-and-like-contention.js > "$out.$mode.k6.log" 2>&1 || true
  date +%s.%N > "$out.$mode.end"
  sleep 2
done

pgstat > "$out.pg-after"

# 정합성 검증: 모든 값이 0이어야 한다
psql_run > "$out.consistency" << 'SQL'
select 'reviews_created', count(*) from reviews
 where book_id = :'book_id' and user_id = any(:'review_users'::uuid[]) and user_id <> :'dup_user';
select 'dup_user_active_reviews', count(*) from reviews
 where book_id = :'book_id' and user_id = :'dup_user' and deleted_at is null;
select 'duplicate_active_reviews', coalesce(sum(cnt - 1), 0) from (
  select count(*) cnt from reviews where deleted_at is null group by user_id, book_id having count(*) > 1) d;
select 'book_review_count_diff', b.review_count - (select count(*) from reviews r where r.book_id = b.id and r.deleted_at is null)
  from books b where b.id = :'book_id';
select 'book_rating_sum_diff', b.rating_sum - (select coalesce(sum(rating), 0) from reviews r where r.book_id = b.id and r.deleted_at is null)
  from books b where b.id = :'book_id';
select 'review_like_count', like_count from reviews where id = :'review_id';
select 'review_like_count_diff', r.like_count - (select count(*) from review_likes l where l.review_id = r.id and l.liked)
  from reviews r where r.id = :'review_id';
select 'like_notifications', count(*) from notifications where review_id = :'review_id';
SQL
cat "$out.consistency"
