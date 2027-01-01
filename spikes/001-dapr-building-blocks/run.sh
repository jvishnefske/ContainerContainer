#!/usr/bin/env bash
# Spike runner: starts redis (lock store) and a self-hosted daprd with the spike components, runs the SDK checks.
# Usage: DAPRD=/path/to/daprd REDIS_SERVER=/path/to/redis-server MVN=mvn ./run.sh [extra daprd args...]
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
redis_port=16379
mkdir -p "$work/components" "$work/blobs"
sed -e "s|DATA_DIR|$work|g" -e "s|REDIS_PORT|$redis_port|g" "$here/components/components.yaml" \
  > "$work/components/components.yaml"

"${REDIS_SERVER:-redis-server}" --port "$redis_port" --save '' --appendonly no >"$work/redis.log" 2>&1 &
redis_pid=$!
"${DAPRD:-daprd}" --app-id spike --mode standalone --resources-path "$work/components" \
  --dapr-http-port 3500 --dapr-grpc-port 50001 --metrics-port 19090 --log-level warn "$@" \
  >"$work/daprd.log" 2>&1 &
daprd_pid=$!
trap 'kill $daprd_pid $redis_pid 2>/dev/null; wait 2>/dev/null; echo "workdir: $work"' EXIT

cd "$here"
DAPR_HTTP_PORT=3500 DAPR_GRPC_PORT=50001 "${MVN:-mvn}" -q -B compile exec:java
