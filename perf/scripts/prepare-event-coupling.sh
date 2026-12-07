#!/usr/bin/env bash
set -euo pipefail

# 로컬 시드 DB에서 실행한다. ./perf/scripts/prepare-event-coupling.sh
# 리뷰가 가장 많은 활성 작성자의 리뷰 20건과, 그 리뷰에 좋아요 이력이 없는 활성 사용자 100명을 고른다.
# 사용자별 Access 토큰과 perf_backup_eda 원복 스냅샷을 함께 만든다.
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
umask 077

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

POSTGRES_DB="${POSTGRES_DB:-deokhugam}"
POSTGRES_USER="${POSTGRES_USER:-deokhugam}"
POSTGRES_CONTAINER="${POSTGRES_CONTAINER:-$(docker compose -f compose.yaml ps -q postgres)}"
OUT="${EVENT_TARGETS:-perf/results/event-coupling-targets.json}"
ACTOR_COUNT="${ACTOR_COUNT:-100}"
REVIEW_COUNT="${REVIEW_COUNT:-20}"
mkdir -p "$(dirname "$OUT")"

# 측정 후에는 대상 리뷰에 좋아요 이력이 생겨 같은 사용자를 다시 고를 수 없다. 처음 만든 대상을 재사용한다
if [[ -f "$OUT" && "${FORCE:-false}" != "true" ]]; then
  echo "[prepare] $OUT 이 이미 있습니다. 새로 만들려면 FORCE=true" >&2
  exit 0
fi

psql_json() {
  docker exec -i "$POSTGRES_CONTAINER" psql -X -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -v ON_ERROR_STOP=1 "$@"
}

raw=$(mktemp "$OUT.raw.XXXXXX")
prepared=$(mktemp "$OUT.XXXXXX")
trap 'rm -f "$raw" "$prepared"' EXIT

psql_json -v actor_count="$ACTOR_COUNT" -v review_count="$REVIEW_COUNT" > "$raw" << 'SQL'
with author as (
    select u.id, u.email, count(r.id) as review_count
    from users u
    join reviews r on r.user_id = u.id and r.deleted_at is null
    where u.deleted_at is null and u.role = 'USER' and u.ranking_stats is not null
    group by u.id, u.email
    order by count(r.id) desc, u.id
    limit 1
), target_reviews as (
    select id from (
        select r.id, row_number() over (order by r.created_at desc, r.id) rn
        from reviews r
        where r.user_id = (select id from author) and r.deleted_at is null
    ) t where rn <= :review_count
), actors as (
    select u.id, u.email
    from users u
    where u.deleted_at is null and u.role = 'USER' and u.ranking_stats is not null
      and u.id <> (select id from author)
      and not exists (
          select 1 from review_likes l
          where l.user_id = u.id and l.review_id in (select id from target_reviews)
      )
    order by u.id
    limit :actor_count
)
select json_build_object(
    'authorId', (select id from author),
    'authorEmail', (select email from author),
    'authorReviewCount', (select review_count from author),
    'today', to_char((now() at time zone 'Asia/Seoul')::date, 'YYYY-MM-DD'),
    'reviewIds', (select coalesce(json_agg(id order by id), '[]'::json) from target_reviews),
    'actors', (
        select coalesce(json_agg(json_build_object('id', id, 'email', email) order by id), '[]'::json)
        from actors
    )
);
SQL

python3 - "$raw" "$REVIEW_COUNT" "$ACTOR_COUNT" << 'PY'
import json, sys

raw, want_reviews, want_actors = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
targets = json.load(open(raw))

if not targets.get("authorId"):
    sys.exit("[prepare] 대상 작성자를 찾지 못했습니다. large 시드로 다시 채우세요.")

reviews = targets.get("reviewIds") or []
actors = targets.get("actors") or []
if want_reviews < 1 or len(reviews) < want_reviews:
    sys.exit(f"[prepare] 대상 리뷰가 부족합니다: {len(reviews)}건")
if want_actors < 1 or len(actors) < want_actors:
    sys.exit(f"[prepare] 좋아요 이력이 없는 활성 사용자가 부족합니다: {len(actors)}명 (필요 {want_actors}명)")
print(f"[prepare] author={targets['authorId']} reviews={len(reviews)} actors={len(actors)}")
PY

# HS256 Access 토큰을 서버와 같은 클레임으로 만든다 (시드 사용자는 로그인 가능한 비밀번호가 없다)
JWT_SECRET="${JWT_SECRET:?JWT_SECRET이 필요합니다}" python3 - "$raw" "$prepared" << 'PY'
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

for actor in targets["actors"]:
    actor["token"] = token(actor)
targets["generatedAt"] = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
json.dump(targets, open(out, "w"), indent=2)
PY

author_id=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["authorId"])' "$prepared")
review_ids=$(python3 -c 'import json,sys; print(",".join(json.load(open(sys.argv[1]))["reviewIds"]))' "$prepared")
actor_ids=$(python3 -c 'import json,sys; print(",".join(u["id"] for u in json.load(open(sys.argv[1]))["actors"]))' "$prepared")
user_ids="{$author_id,$actor_ids}"

# 오늘 날짜로 맞춘 뒤 대상의 기존 상태를 보관한다.
psql_json -v user_ids="$user_ids" -v review_ids="{$review_ids}" -v author_id="$author_id" << 'SQL'
begin;
update users u
set ranking_stats = jsonb_set(
        u.ranking_stats::jsonb,
        '{current,daily,date}',
        to_jsonb((now() at time zone 'Asia/Seoul')::date)
    )::text
where u.id = any(:'user_ids'::uuid[])
  and u.ranking_stats is not null
  and coalesce(u.ranking_stats::jsonb -> 'current' -> 'daily' ->> 'date', '')
      <> to_char((now() at time zone 'Asia/Seoul')::date, 'YYYY-MM-DD');
create schema if not exists perf_backup_eda;
drop table if exists perf_backup_eda.reviews, perf_backup_eda.users, perf_backup_eda.notifications;
create table perf_backup_eda.reviews as
    select id, like_count, comment_count, version, updated_at
    from reviews where id = any(:'review_ids'::uuid[]);
create table perf_backup_eda.users as
    select id, ranking_stats, daily_score, weekly_score, monthly_score, all_time_score,
           ranking_published_on, updated_at
    from users where id = any(:'user_ids'::uuid[]);
create table perf_backup_eda.notifications as
    select id from notifications
    where review_id = any(:'review_ids'::uuid[]) and user_id = :'author_id'::uuid;
commit;
SQL

mv "$prepared" "$OUT"
echo "[prepare] author=$author_id -> $OUT"
