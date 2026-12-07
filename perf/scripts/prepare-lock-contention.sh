#!/usr/bin/env bash
set -euo pipefail

# 사용법: ./perf/scripts/prepare-lock-contention.sh
# 동시성 측정 대상(도서·리뷰·사용자)을 고르고, 사용자별 Access 토큰과 원복용 백업을 만든다.
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

POSTGRES_DB="${POSTGRES_DB:-deokhugam}"
POSTGRES_USER="${POSTGRES_USER:-deokhugam}"
POSTGRES_CONTAINER="${POSTGRES_CONTAINER:-$(docker compose -f compose.yaml ps -q postgres)}"
OUT="${CONTENTION_TARGETS:-perf/results/lock-contention-targets.json}"
REVIEW_USERS="${REVIEW_USERS:-51}"
LIKE_USERS="${LIKE_USERS:-100}"
mkdir -p "$(dirname "$OUT")"

# 측정 후에는 대상 리뷰에 좋아요 이력이 생겨 같은 사용자를 다시 고를 수 없다. 처음 만든 대상을 재사용한다
if [[ -f "$OUT" && "${FORCE:-false}" != "true" ]]; then
  echo "[prepare] $OUT 이 이미 있습니다. 새로 만들려면 FORCE=true" >&2
  exit 0
fi

psql_json() {
  docker exec -i "$POSTGRES_CONTAINER" psql -X -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At "$@"
}

# 리뷰가 가장 많은 도서, 좋아요가 가장 많은 리뷰를 고른다.
# 사용자는 대상 도서에 리뷰가 없고 대상 리뷰에 좋아요 이력이 없는 활성 사용자로 한정해 원복을 단순하게 한다.
psql_json -v review_users="$REVIEW_USERS" -v like_users="$LIKE_USERS" > "$OUT.raw" << 'SQL'
with book as (
    select id from books where deleted_at is null order by review_count desc, id limit 1
), review as (
    select id, user_id from reviews where deleted_at is null order by like_count desc, id limit 1
)
select json_build_object(
    'bookId', (select id from book),
    'reviewId', (select id from review),
    'reviewAuthorId', (select user_id from review),
    'reviewUsers', (
        select json_agg(json_build_object('id', u.id, 'email', u.email) order by u.id)
        from (
            select id, email from users u
            where deleted_at is null and role = 'USER'
              and not exists (select 1 from reviews r where r.user_id = u.id and r.book_id = (select id from book))
            order by id limit :review_users
        ) u
    ),
    'likeUsers', (
        select json_agg(json_build_object('id', u.id, 'email', u.email) order by u.id)
        from (
            select id, email from users u
            where deleted_at is null and role = 'USER'
              and not exists (select 1 from review_likes l where l.user_id = u.id and l.review_id = (select id from review))
            order by id limit :like_users
        ) u
    )
);
SQL

# HS256 Access 토큰을 서버와 같은 클레임으로 만든다 (시드 사용자는 로그인 가능한 비밀번호가 없다)
JWT_SECRET="${JWT_SECRET:?JWT_SECRET이 필요합니다}" python3 - "$OUT.raw" "$OUT" << 'PY'
import base64, hashlib, hmac, json, os, sys, time, uuid

raw, out = sys.argv[1], sys.argv[2]
secret = os.environ["JWT_SECRET"].encode()
targets = json.load(open(raw))

def b64(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()

def token(user):
    now = int(time.time())
    header = {"alg": "HS256"}
    claims = {
        "iss": "deokhugam", "iat": now, "exp": now + 6 * 3600, "jti": str(uuid.uuid4()),
        "sub": user["id"], "email": user["email"], "role": "USER", "type": "access",
    }
    signing = f"{b64(json.dumps(header).encode())}.{b64(json.dumps(claims).encode())}"
    signature = hmac.new(secret, signing.encode(), hashlib.sha256).digest()
    return f"{signing}.{b64(signature)}"

for key in ("reviewUsers", "likeUsers"):
    for user in targets[key]:
        user["token"] = token(user)
json.dump(targets, open(out, "w"), indent=2)
os.remove(raw)
PY

book_id=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["bookId"])' "$OUT")
review_id=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["reviewId"])' "$OUT")
user_ids=$(python3 -c '
import json, sys
t = json.load(open(sys.argv[1]))
ids = {u["id"] for u in t["likeUsers"]} | {t["reviewAuthorId"]}
print(",".join(sorted(ids)))' "$OUT")

# 측정마다 같은 상태에서 시작하도록 원래 값을 별도 스키마에 보관한다 (최초 1회)
psql_json -v book_id="$book_id" -v review_id="$review_id" -v user_ids="{$user_ids}" << 'SQL'
create schema if not exists perf_backup;
create table if not exists perf_backup.books as
    select id, review_count, rating_sum, rating, version, updated_at from books where id = :'book_id';
create table if not exists perf_backup.reviews as
    select id, like_count, updated_at from reviews where id = :'review_id';
create table if not exists perf_backup.users as
    select id, updated_at, ranking_stats, daily_score, weekly_score, monthly_score, all_time_score,
           ranking_published_on
    from users where id = any(:'user_ids'::uuid[]);
SQL

echo "[prepare] book=$book_id review=$review_id -> $OUT"
