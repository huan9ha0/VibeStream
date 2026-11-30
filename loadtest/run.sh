#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mode=${1:-comments}
rate=${2:-100}
duration=${3:-2m}
prefix=$(python3 -c 'import uuid; print(str(uuid.uuid4())[:24])')
exec bash loadtest/compose.sh run --rm -T \
  -e MODE="$mode" -e RATE="$rate" -e DURATION="$duration" -e RUN_PREFIX="$prefix" \
  -e MAX_VUS="${MAX_VUS:-200}" -e HOT_RATIO="${HOT_RATIO:-0.8}" -e P99_MS="${P99_MS:-500}" -e VIDEOS="${VIDEOS:-1000}" \
  -e DIST="${DIST:-zipf}" -e ZIPF_S="${ZIPF_S:-0.8}" -e PREALLOC_VUS="${PREALLOC_VUS:-50}" \
  k6 run /scripts/workload.js
