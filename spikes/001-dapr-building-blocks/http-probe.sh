#!/usr/bin/env bash
# Probe the daprd HTTP API (the path the production client uses, no SDK) for binary bindings, pub/sub and state.
# Usage: DAPRD=/path/to/daprd ./http-probe.sh
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
W="$(mktemp -d)"
mkdir -p "$W/components" "$W/blobs"
# all components except the redis lock store
sed -e "s|DATA_DIR|$W|g" "$here/components/components.yaml" | awk 'BEGIN{RS="---"} !/lockstore/ {printf "%s---", $0}' \
  > "$W/components/c.yaml"
"${DAPRD:-daprd}" --app-id probe --resources-path "$W/components" --dapr-http-port 3510 --dapr-grpc-port 50011 \
  --metrics-port 19091 --log-level warn >"$W/daprd.log" 2>&1 &
P=$!
trap 'kill $P 2>/dev/null; wait $P 2>/dev/null' EXIT
for _ in $(seq 50); do curl -sf localhost:3510/v1.0/healthz >/dev/null && break; sleep 0.1; done
u=localhost:3510/v1.0
j='content-type: application/json'
rnd() { python3 -c "import os,sys; sys.stdout.buffer.write(os.urandom($1))"; }
rnd 3000 >"$W/in.bin"
B64=$(base64 -w0 "$W/in.bin")
curl -s -o /dev/null -w "create(base64 json)=%{http_code}\n" -X POST $u/bindings/blobs -H "$j" \
  -d "{\"operation\":\"create\",\"data\":\"$B64\",\"metadata\":{\"fileName\":\"p1\"}}"
if cmp -s "$W/in.bin" "$W/blobs/p1"; then echo "on-disk: raw bytes (binding base64-decoded the data)"
else echo "on-disk: NOT raw ($(stat -c %s "$W/blobs/p1") B, starts $(head -c 16 "$W/blobs/p1"))"; fi
curl -s -X POST $u/bindings/blobs -H "$j" -d '{"operation":"get","metadata":{"fileName":"p1"}}' -o "$W/out.bin" \
  -w "get=%{http_code} content-type=%{content_type} bytes=%{size_download}\n"
if cmp -s "$W/in.bin" "$W/out.bin"; then echo "get body: raw bytes match"; else echo "get body: differs"; fi
mkdir -p "$W/blobs/ab/cd"
curl -s -o /dev/null -w "create nested fileName ab/cd/x=%{http_code}\n" -X POST $u/bindings/blobs -H "$j" \
  -d '{"operation":"create","data":"aGk=","metadata":{"fileName":"ab/cd/x"}}'
ls -R "$W/blobs" | tr '\n' ' '; echo
curl -s -X POST $u/bindings/blobs -H "$j" -d '{"operation":"get","metadata":{"fileName":"nope"}}' \
  -w " <- get missing=%{http_code}\n"
curl -s -X POST $u/bindings/blobs -H "$j" -d '{"operation":"delete","metadata":{"fileName":"nope"}}' \
  -w " <- delete missing=%{http_code}\n"
curl -s -X POST $u/bindings/blobs -H "$j" -d '{"operation":"delete","metadata":{"fileName":"p1"}}' \
  -w " <- delete p1=%{http_code}\n"
rnd $((5 * 1024 * 1024)) | base64 -w0 | sed 's/.*/{"operation":"create","data":"&","metadata":{"fileName":"big"}}/' >"$W/big.json"
curl -s -X POST $u/bindings/blobs -H "$j" --data-binary @"$W/big.json" -o "$W/big.out" -w "create 5MiB(~6.7MiB json)=%{http_code} " ; head -c 200 "$W/big.out"; echo
curl -s -o /dev/null -X POST $u/publish/pubsub/t1 -H 'content-type: application/cloudevents+json' \
  -d '{"specversion":"1.0","id":"e1","source":"artifactory","type":"x","datacontenttype":"application/json","data":{"a":1}}' \
  -w "publish cloudevent=%{http_code}\n"
curl -s -X POST $u/publish/nosuch/t1 -H "$j" -d '{}' -w " <- publish unknown pubsub=%{http_code}\n"
curl -s -o /dev/null -X POST $u/state/statestore -H "$j" -d '[{"key":"k","value":{"v":1}}]' -w "state save=%{http_code}\n"
curl -s -i $u/state/statestore/k | tr -d '\r' | grep -iE "^etag|^\{"
curl -s -o /dev/null -w "state get missing=%{http_code}\n" $u/state/statestore/missing
curl -s -X POST $u/state/statestore -H "$j" -d '[{"key":"k","value":2,"etag":"bogus","options":{"concurrency":"first-write"}}]' \
  -w " <- stale etag save=%{http_code}\n"
curl -s -X POST $u/state/statestore -H "$j" -d '[{"key":"k","value":3,"options":{"concurrency":"first-write"}}]' \
  -w " <- first-write with NO etag on an existing key=%{http_code}\n"
curl -s -X POST $u/state/statestore -H "$j" -d '[{"key":"fresh","value":3,"options":{"concurrency":"first-write"}}]' \
  -w " <- first-write with NO etag on a new key=%{http_code}\n"
curl -s -o /dev/null -X DELETE $u/state/statestore/k -H 'If-Match: bogus' -w "delete with stale If-Match=%{http_code}\n"
curl -s -o /dev/null -X DELETE $u/state/statestore/missing -w "delete missing key=%{http_code}\n"
curl -s $u/metadata | head -c 600; echo
