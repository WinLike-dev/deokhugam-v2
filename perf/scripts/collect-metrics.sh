#!/usr/bin/env bash
set -euo pipefail

# 사용법: ./perf/scripts/collect-metrics.sh [label]
LABEL="${1:-snapshot}"
BASE_URL="${BASE_URL:-http://localhost:8080}"
OUT_DIR="${OUT_DIR:-perf/results}"
mkdir -p "$OUT_DIR"

TS="$(date +%Y%m%d-%H%M%S)"
OUT_FILE="$OUT_DIR/${LABEL}-${TS}.metrics.txt"

curl -fsS "${BASE_URL}/actuator/prometheus" \
  | grep -E '^(http_server_requests_seconds_(count|sum|max)|hikaricp_connections_(active|pending|idle|max|timeout_total)|hikaricp_connections_acquire_seconds_(count|sum|max)|tomcat_threads_(busy|current)_threads|jvm_memory_used_bytes\{.*area="heap"|jvm_gc_pause_seconds_(count|sum|max)|process_cpu_usage|deokhugam_|resilience4j_circuitbreaker_)' \
  > "$OUT_FILE"

echo "[metrics] saved -> $OUT_FILE ($(wc -l < "$OUT_FILE" | tr -d ' ') lines)"
