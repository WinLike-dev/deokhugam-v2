#!/usr/bin/env bash
set -euo pipefail

# 사용법: ./perf/scripts/run-search-benchmark.sh <label>
# 재현율 점검 → k6 검색 부하 측정(+Prometheus·pg_stat 스냅샷) → EXPLAIN 순으로 남긴다.
# EXPLAIN=true면 도서·리뷰 ILIKE 실행 계획까지 캡처한다. 결과는 perf/results/search-<label>.*
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

LABEL="${1:?label이 필요합니다}"
OUT_DIR="${OUT_DIR:-perf/results}"
BASE_URL="${BASE_URL:-http://localhost:8080}"
VUS="${VUS:-100}"
WARMUP="${WARMUP:-5s}"
DURATION="${DURATION:-25s}"
EXPLAIN="${EXPLAIN:-false}"
POSTGRES_CONTAINER="${POSTGRES_CONTAINER:-$(docker compose -f compose.yaml ps -q postgres)}"
out="$OUT_DIR/search-$LABEL"
mkdir -p "$OUT_DIR"

if [[ -z "$POSTGRES_CONTAINER" ]]; then
  echo "[search] pg_stat·EXPLAIN 캡처에 필요한 PostgreSQL 컨테이너가 없습니다" >&2
  exit 1
fi

psql_run() {
  docker exec -i "$POSTGRES_CONTAINER" psql -X -q -U "${POSTGRES_USER:-deokhugam}" \
    -d "${POSTGRES_DB:-deokhugam}" -At -v ON_ERROR_STOP=1 "$@"
}

pgstat() {
  psql_run -c "select xact_commit, xact_rollback, deadlocks, tup_returned, tup_fetched, blks_read, blks_hit from pg_stat_database where datname = current_database()"
}

# 도서·리뷰 대표 키워드: 부분일치 / 띄어쓰기 / 설명·출판사 / 조사 변형을 섞는다
recall_queries=(
  "books|자바프로그래밍"
  "books|자바 프로그래밍"
  "books|스프링 부트"
  "books|데이터베이스 설계"
  "books|성능 튜닝"
  "books|한빛미디어"
  "reviews|트래픽 병목"
  "reviews|자바 프로그래밍"
  "reviews|트래픽 병목이"
  "reviews|실행 계획을"
)

recall() {
  printf '%-9s | %-22s | %-6s | %-13s | %-14s\n' \
    "target" "keyword" "status" "totalElements" "content.length"
  printf -- '----------+------------------------+--------+---------------+---------------\n'
  for row in "${recall_queries[@]}"; do
    local target="${row%%|*}"
    local keyword="${row#*|}"
    local order_by
    if [[ "$target" == "books" ]]; then
      order_by="title"
    else
      order_by="createdAt"
    fi
    local body
    body=$(mktemp "$out.recall.body.XXXXXX")
    local status
    status=$(curl -sS -G -o "$body" -w '%{http_code}' \
      --data-urlencode "keyword=$keyword" \
      --data-urlencode "orderBy=$order_by" \
      --data-urlencode "direction=DESC" \
      --data-urlencode "limit=20" \
      "$BASE_URL/api/$target" 2>/dev/null) || status=000
    local total content
    read -r total content <<< "$(python3 - "$body" << 'PY'
import json, sys
try:
    data = json.load(open(sys.argv[1]))
    print(data.get("totalElements", 0), len(data.get("content") or []))
except Exception:
    print("-", "-")
PY
)"
    rm -f "$body"
    printf '%-9s | %-22s | %-6s | %-13s | %-14s\n' "$target" "$keyword" "$status" "$total" "$content"
  done
}

echo "[search] 재현율 점검 ($LABEL)"
recall | tee "$out.recall.txt"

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

echo "[search] k6 측정 시작 (vus=$VUS warmup=$WARMUP duration=$DURATION)"
VUS="$VUS" WARMUP="$WARMUP" DURATION="$DURATION" LABEL="$LABEL" \
  BASE_URL="$BASE_URL" SUMMARY_JSON="$out.json" \
  k6 run perf/k6/04-book-review-search.js > "$out.k6.log" 2>&1 || true

pgstat > "$out.pg-after"

if [[ "$EXPLAIN" == "true" ]]; then
  echo "[search] EXPLAIN (ANALYZE, BUFFERS) 캡처"
  # containsIgnoreCase는 lower(col) LIKE '%kw%' 형태라 ILIKE 실행 계획과 같다
  cat > "$out.explain.sql" << 'SQL'
\echo /api/books?keyword=자바프로그래밍&orderBy=title&direction=DESC&limit=20
EXPLAIN (ANALYZE, BUFFERS)
SELECT b."id", b."title", b."author", b."isbn", b."created_at"
FROM "books" b
WHERE b."deleted_at" IS NULL
  AND (b."title" ILIKE '%자바프로그래밍%'
       OR b."author" ILIKE '%자바프로그래밍%'
       OR CAST(b."isbn" AS varchar) LIKE '%자바프로그래밍%')
ORDER BY b."title" DESC, b."created_at" DESC
FETCH FIRST 21 ROWS ONLY;

\echo GET /api/books count (totalElements)
EXPLAIN (ANALYZE, BUFFERS)
SELECT count(b."id")
FROM "books" b
WHERE b."deleted_at" IS NULL
  AND (b."title" ILIKE '%자바프로그래밍%'
       OR b."author" ILIKE '%자바프로그래밍%'
       OR CAST(b."isbn" AS varchar) LIKE '%자바프로그래밍%');

\echo /api/reviews?keyword=트래픽 병목&orderBy=createdAt&direction=DESC&limit=20
EXPLAIN (ANALYZE, BUFFERS)
SELECT r."id", r."content", r."created_at"
FROM "reviews" r
JOIN "books" b ON b."id" = r."book_id"
JOIN "users" u ON u."id" = r."user_id"
WHERE r."deleted_at" IS NULL
  AND (u."name" ILIKE '%트래픽 병목%'
       OR r."content" ILIKE '%트래픽 병목%'
       OR b."title" ILIKE '%트래픽 병목%')
ORDER BY r."created_at" DESC
FETCH FIRST 21 ROWS ONLY;

\echo GET /api/reviews count (totalElements)
EXPLAIN (ANALYZE, BUFFERS)
SELECT count(r."id")
FROM "reviews" r
JOIN "books" b ON b."id" = r."book_id"
JOIN "users" u ON u."id" = r."user_id"
WHERE r."deleted_at" IS NULL
  AND (u."name" ILIKE '%트래픽 병목%'
       OR r."content" ILIKE '%트래픽 병목%'
       OR b."title" ILIKE '%트래픽 병목%');
SQL
  docker exec -i "$POSTGRES_CONTAINER" psql -X -U "${POSTGRES_USER:-deokhugam}" \
    -d "${POSTGRES_DB:-deokhugam}" -v ON_ERROR_STOP=1 -f - \
    < "$out.explain.sql" > "$out.explain.txt" 2>&1 || true
fi

echo "[search] 완료 → $out.recall.txt, $out.k6.log, $out.json, $out.metrics, $out.pg-before/after"
if [[ "$EXPLAIN" == "true" ]]; then
  echo "[search] EXPLAIN → $out.explain.txt"
fi
