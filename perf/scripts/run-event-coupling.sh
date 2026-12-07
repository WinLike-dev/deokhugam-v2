#!/usr/bin/env bash
set -euo pipefail

# 로컬 시드 DB에서 실행한다. ./perf/scripts/run-event-coupling.sh <label>
# 각 시나리오 전 상태를 원복하고 좋아요 취소 → Lost Update → 쓰기 이벤트 결합 순으로 실행한다.
# RESET_ONLY=true면 원복만 한다. WAIT_ASYNC_SEC는 비동기 소비 완료의 최대 대기 시간(초)이다.
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

LABEL="${1:?label이 필요합니다}"
TARGETS="${EVENT_TARGETS:-perf/results/event-coupling-targets.json}"
OUT_DIR="${OUT_DIR:-perf/results}"
WAIT_ASYNC_SEC="${WAIT_ASYNC_SEC:-0}"
POSTGRES_CONTAINER="${POSTGRES_CONTAINER:-$(docker compose -f compose.yaml ps -q postgres)}"
if [[ ! "$WAIT_ASYNC_SEC" =~ ^[0-9]+$ ]]; then
  echo "[run] WAIT_ASYNC_SEC는 0 이상의 정수여야 합니다" >&2
  exit 1
fi
WAIT_ASYNC_SEC=$((10#$WAIT_ASYNC_SEC))
if (( WAIT_ASYNC_SEC > 0 )); then
  KAFKA_CONTAINER="${KAFKA_CONTAINER:-$(docker compose -f compose.yaml -f compose.v2.yaml ps -q kafka)}"
  if [[ -z "$KAFKA_CONTAINER" ]]; then
    echo "[run] 소비 완료를 확인할 로컬 Kafka 컨테이너가 필요합니다" >&2
    exit 1
  fi
fi
out="$OUT_DIR/eda-$LABEL"

if [[ ! -f "$TARGETS" ]]; then
  echo "[run] 대상 파일이 없습니다: $TARGETS (먼저 prepare-event-coupling.sh 실행)" >&2
  exit 1
fi

targets_abs="$(cd "$(dirname "$TARGETS")" && pwd)/$(basename "$TARGETS")"
author_id=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["authorId"])' "$TARGETS")
review_id=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["reviewIds"][0])' "$TARGETS")
review_ids=$(python3 -c 'import json,sys; print(",".join(json.load(open(sys.argv[1]))["reviewIds"]))' "$TARGETS")
actor_id=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["actors"][0]["id"])' "$TARGETS")
actor_ids=$(python3 -c 'import json,sys; print(",".join(u["id"] for u in json.load(open(sys.argv[1]))["actors"]))' "$TARGETS")
mkdir -p "$OUT_DIR"

psql_run() {
  docker exec -i "$POSTGRES_CONTAINER" psql -X -q -U "${POSTGRES_USER:-deokhugam}" \
    -d "${POSTGRES_DB:-deokhugam}" -At -v ON_ERROR_STOP=1 \
    -v author_id="$author_id" -v review_id="$review_id" -v actor_id="$actor_id" \
    -v review_ids="{$review_ids}" -v actor_ids="{$actor_ids}" "$@"
}

snapshot_matches=$(psql_run << 'SQL'
select array(select id from perf_backup_eda.reviews order by id)
       = array(select id from unnest(:'review_ids'::uuid[]) as target(id) order by id)
   and array(select id from perf_backup_eda.users order by id)
       = array(select id from unnest(array_append(:'actor_ids'::uuid[], :'author_id'::uuid)) as target(id) order by id)
   and to_regclass('perf_backup_eda.notifications') is not null;
SQL
)
if [[ "$snapshot_matches" != t ]]; then
  echo "[run] 시드 DB와 대상 파일에 맞는 스냅샷이 필요합니다" >&2
  exit 1
fi

reset_state() {
  psql_run << 'SQL'
begin;
delete from review_likes
 where review_id = any(:'review_ids'::uuid[]) and user_id = any(:'actor_ids'::uuid[]);
delete from comments
 where review_id = any(:'review_ids'::uuid[]) and user_id = any(:'actor_ids'::uuid[])
   and content like 'perf-eda-%';
delete from notifications n
 where n.review_id = any(:'review_ids'::uuid[]) and n.user_id = :'author_id'::uuid
   and n.type in ('LIKE', 'COMMENT')
   and not exists (select 1 from perf_backup_eda.notifications s where s.id = n.id);
update reviews r
 set like_count = s.like_count, comment_count = s.comment_count,
     version = s.version, updated_at = s.updated_at
 from perf_backup_eda.reviews s where r.id = s.id and r.id = any(:'review_ids'::uuid[]);
update users u
 set ranking_stats = s.ranking_stats, daily_score = s.daily_score,
     weekly_score = s.weekly_score, monthly_score = s.monthly_score,
     all_time_score = s.all_time_score, ranking_published_on = s.ranking_published_on,
     updated_at = s.updated_at
 from perf_backup_eda.users s where u.id = s.id
   and (u.id = :'author_id'::uuid or u.id = any(:'actor_ids'::uuid[]));
-- prepare 이후 날짜가 바뀌어도 이벤트가 INVALID_INPUT으로 유실되지 않게 current.daily.date를 오늘로 맞춘다
update users u
 set ranking_stats = jsonb_set(
         u.ranking_stats::jsonb,
         '{current,daily,date}',
         to_jsonb((now() at time zone 'Asia/Seoul')::date)
     )::text
 where (u.id = :'author_id'::uuid or u.id = any(:'actor_ids'::uuid[]))
   and u.ranking_stats is not null;
commit;
SQL
}

pgstat() {
  psql_run -c "select xact_commit, xact_rollback, deadlocks from pg_stat_database where datname = current_database()"
}

run_mode() {
  local mode="$1"
  local summary
  summary=$(mktemp "$out.$mode.json.XXXXXX")
  date +%s.%N > "$out.$mode.start"
  if ! MODE="$mode" LABEL="$LABEL" EVENT_TARGETS="$targets_abs" SUMMARY_JSON="$summary" \
    k6 run perf/k6/03-write-event-coupling.js > "$out.$mode.k6.log" 2>&1 || [[ ! -s "$summary" ]]; then
    rm -f "$summary"
    echo "[run] $mode 측정 실패: $out.$mode.k6.log" >&2
    return 1
  fi
  mv "$summary" "$out.$mode.json"
  date +%s.%N > "$out.$mode.end"
}

wait_async() {
  if (( WAIT_ASYNC_SEC == 0 )); then
    return
  fi

  local deadline=$((SECONDS + WAIT_ASYNC_SEC))
  local drained lag
  echo "[wait] 아웃박스와 Kafka 소비 완료 대기 (최대 ${WAIT_ASYNC_SEC}s)"
  while :; do
    if ! drained=$(psql_run -c "select not exists (select 1 from outbox_events where status = 'PENDING')"); then
      return 1
    fi
    if [[ "$drained" == t ]] && lag=$(docker exec "$KAFKA_CONTAINER" \
        /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:29092 --timeout 3000 \
        --describe --group deokhugam-user-activity --group deokhugam-notification 2>/dev/null) &&
        awk '
          $1 == "deokhugam-user-activity" || $1 == "deokhugam-notification" {
            seen[$1] = 1
            if ($6 != "0" && !($5 == "0" && $6 == "-")) pending = 1
          }
          END { exit pending || !seen["deokhugam-user-activity"] || !seen["deokhugam-notification"] }
        ' <<< "$lag"; then
      return
    fi
    if (( SECONDS >= deadline )); then
      echo "[run] 제한 시간 안에 비동기 소비가 끝나지 않았습니다" >&2
      return 1
    fi
    sleep 1
  done
}

wait_async
reset_state
if [[ "${RESET_ONLY:-false}" == "true" ]]; then
  echo "[reset] author=$author_id reviews=($review_ids)"
  exit 0
fi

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

run_mode unlike_check
wait_async
sleep 1

# 좋아요 취소 뒤 남은 활성 좋아요와 author/actor allTime 지표 변화로 미차감 여부를 확인한다
psql_run > "$out.unlike_check.consistency" << 'SQL'
select 'like_active_after_toggle',
       (select count(*) from review_likes
         where review_id = :'review_id'::uuid and user_id = :'actor_id'::uuid and liked = true);
select 'author_alltime_review_like_delta',
       ((u.ranking_stats::jsonb #>> '{current,allTime,metrics,reviewLikeCount}')::bigint
        - (s.ranking_stats::jsonb #>> '{current,allTime,metrics,reviewLikeCount}')::bigint)
from users u join perf_backup_eda.users s on s.id = u.id
where u.id = :'author_id'::uuid;
select 'actor_alltime_participated_like_delta',
       ((u.ranking_stats::jsonb #>> '{current,allTime,metrics,participatedLikeCount}')::bigint
        - (s.ranking_stats::jsonb #>> '{current,allTime,metrics,participatedLikeCount}')::bigint)
from users u join perf_backup_eda.users s on s.id = u.id
where u.id = :'actor_id'::uuid;
SQL
cat "$out.unlike_check.consistency"

reset_state
sleep 1
run_mode lost_update
wait_async
sleep 1

# 실제 생성된 댓글 수와 author allTime reviewCommentCount 증가분을 대조해 유실 건수·유실률을 낸다
psql_run > "$out.lost_update.consistency" << 'SQL'
with created as (
    select count(*)::bigint as comments_created
    from comments
    where review_id = any(:'review_ids'::uuid[])
      and user_id = any(:'actor_ids'::uuid[])
      and content like 'perf-eda-l-%'
      and deleted_at is null
), author as (
    select ((u.ranking_stats::jsonb #>> '{current,allTime,metrics,reviewCommentCount}')::bigint
            - (s.ranking_stats::jsonb #>> '{current,allTime,metrics,reviewCommentCount}')::bigint) as author_delta
    from users u
    join perf_backup_eda.users s on s.id = u.id
    where u.id = :'author_id'::uuid
), lost as (
    select created.comments_created, author.author_delta,
           greatest(created.comments_created - author.author_delta, 0) as lost_update_count
    from created, author
)
select 'comments_created', comments_created from lost
union all
select 'author_alltime_review_comment_delta', author_delta from lost
union all
select 'lost_update_count', lost_update_count from lost
union all
select 'lost_update_rate_pct',
       case when comments_created = 0 then 0::numeric
            else round(lost_update_count * 100.0 / comments_created, 2) end
from lost
union all
select 'notifications_created',
       (select count(*) from notifications n
         where n.review_id = any(:'review_ids'::uuid[]) and n.user_id = :'author_id'::uuid
           and n.type = 'COMMENT'
           and not exists (select 1 from perf_backup_eda.notifications s where s.id = n.id));
SQL
cat "$out.lost_update.consistency"

reset_state
sleep 1

run_mode coupling
drain_status=0
wait_async || drain_status=$?

pgstat > "$out.pg-after"

python3 - "$out" << 'PY' | tee "$out.summary.txt"
import json, os, sys

base = sys.argv[1]
for mode in ("coupling", "lost_update", "unlike_check"):
    path = f"{base}.{mode}.json"
    data = json.load(open(path))
    for name, scenario in data.get("scenarios", {}).items():
        outcomes = scenario.get("outcomes", {})
        latency = scenario.get("latencyMs", {})
        rps = scenario.get("rps")
        rps_text = "-" if rps is None else f"{rps:.2f}"
        print(
            f"{mode}/{name}: requests={scenario.get('requests', 0)} rps={rps_text} "
            f"2xx={outcomes.get('2xx', 0)} 4xx={outcomes.get('4xx', 0)} "
            f"5xx={outcomes.get('5xx', 0)} no_response={outcomes.get('no_response', 0)} "
            f"other={outcomes.get('other', 0)}"
        )
        print(
            f"  latency avg={latency.get('avg')} p50={latency.get('p50')} p95={latency.get('p95')} "
            f"p99={latency.get('p99')} max={latency.get('max')}"
        )
for label, path in (
    ("lost_update", f"{base}.lost_update.consistency"),
    ("unlike_check", f"{base}.unlike_check.consistency"),
):
    if os.path.exists(path):
        print(f"[{label} consistency]")
        print(open(path).read().rstrip())
PY
exit "$drain_status"
