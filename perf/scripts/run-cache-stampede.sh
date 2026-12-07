#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
warmup_seconds="${WARMUP_SECONDS:-10}"
measure_seconds="${MEASURE_SECONDS:-30}"
redis_container="${REDIS_CONTAINER:-$(docker compose -f compose.v2.yaml ps -q redis)}"
redis_db="${REDIS_DATABASE:-0}"

if [[ -z "$redis_container" ]]; then
  echo "Redis 컨테이너가 실행 중이지 않습니다." >&2
  exit 1
fi
if ! [[ "$warmup_seconds" =~ ^[1-9][0-9]*$ && "$measure_seconds" =~ ^[1-9][0-9]*$ ]]; then
  echo "WARMUP_SECONDS와 MEASURE_SECONDS는 양의 정수여야 합니다." >&2
  exit 1
fi

redis_cli() {
  docker exec "$redis_container" redis-cli -n "$redis_db" "$@"
}

k6_pid=
cleanup() {
  if [[ -n "$k6_pid" ]]; then
    kill "$k6_pid" 2>/dev/null || true
    wait "$k6_pid" 2>/dev/null || true
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

start=$(date +%s)
WARMUP="${warmup_seconds}s" DURATION="${measure_seconds}s" STAMPEDE_WINDOWS=true \
  k6 run perf/k6/01-dashboard-book-read.js "$@" &
k6_pid=$!

for ((second=5; second<measure_seconds; second+=5)); do
  # 대상 키를 모아 단일 DEL로 삭제한다. 락과 다른 기능의 키는 남긴다.
  delay=$((start + warmup_seconds + second - 1 - $(date +%s)))
  if ((delay > 0)); then
    sleep "$delay"
  fi
  scanned=$(redis_cli --scan --pattern 'cache:*')
  keys=()
  while IFS= read -r key; do
    case "$key" in
      cache:popular-books:*|cache:popular-reviews:*|cache:power-users:*|cache:book:detail:*)
        keys+=("$key")
        ;;
    esac
  done <<< "$scanned"
  delay=$((start + warmup_seconds + second - $(date +%s)))
  if ((delay > 0)); then
    sleep "$delay"
  fi
  if ! kill -0 "$k6_pid" 2>/dev/null; then
    break
  fi
  deleted=0
  if [[ ${#keys[@]} -gt 0 ]]; then
    deleted=$(redis_cli DEL "${keys[@]}")
  fi
  echo "[stampede] $(date -u +%FT%TZ) measure=${second}s deleted=$deleted"
done

wait "$k6_pid"
k6_pid=
