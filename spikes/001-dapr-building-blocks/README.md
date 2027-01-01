# 001: Dapr building blocks from the fork's JDK 25 with a real daprd

Throwaway spike (not a reactor module). Question: can the fork use Dapr's state store (save, get, etag concurrency,
transactions), pub/sub, output bindings for blobs and distributed locks, from JDK 25, with a self-hosted daprd and no
Docker, and which limits shape the real design?

## Setup (as run on 2027-01-01, rainier, NixOS)

- daprd **1.19.3**, the release binary `daprd_linux_amd64.tar.gz` from github.com/dapr/dapr (sha256
  `11b76f0f4795f49fab54fdab46c991169068541c610d7c7f9280e39a6dbe3b23`, matches the release's `.sha256`). It is a
  static Go binary and runs on NixOS as is. nixpkgs has `dapr-cli` but not the runtime; `dapr init --slim` only
  downloads this same binary.
- Components (`components/components.yaml`): `state.sqlite`, `pubsub.in-memory`, `bindings.localstorage`,
  `lock.redis` (the only lock component Dapr has) against redis 8.8.4 from nixpkgs.
- Dapr Java SDK **io.dapr:dapr-sdk 1.19.3** on OpenJDK 25.0.5 (`Spike.java`), and the raw HTTP API with curl
  (`http-probe.sh`), which is the path the fork's client uses.

Run: `DAPRD=.../daprd REDIS_SERVER=.../redis-server MVN=mvn ./run.sh` and `DAPRD=.../daprd ./http-probe.sh`.

## Results (SDK run, default daprd flags)

| Check | Result |
|---|---|
| sidecar ready (`waitForSidecar`) | PASS, 75 ms |
| state save/get | PASS, etag returned |
| etag optimistic concurrency (first-write, stale etag) | PASS: `ABORTED ... possible etag mismatch`, value kept |
| state transaction commit (2 upserts + 1 delete) | PASS |
| transaction with one stale-etag op | PASS: whole transaction rolled back (`INTERNAL ... etag mismatch`) |
| sequential save latency | 3.5 ms/op (run 2: 5.3 ms/op), 200 saves, sqlite |
| pub/sub, streaming subscription (no app port) | PASS, 100/100 received in 62 ms |
| binding put/get 0 B, 1 KiB, 1 MiB, 3 MiB | PASS, bytes identical (sha-256), 1 to 32 ms |
| binding put/get 8 MiB | **FAIL**: `RESOURCE_EXHAUSTED: grpc: received message larger than max (8388653 vs. 4194304)` |
| 8 MiB again with `--max-body-size 16Mi` | **FAIL**, now client side: the SDK's gRPC channel caps at 4 MiB too |
| binding delete, then get | PASS (get fails: `file not found`) |
| lock acquire / contend / wrong-owner unlock / release / re-acquire | PASS: `a=true b=false unlock(b)=LOCK_BELONG_TO_OTHERS unlock(a)=SUCCESS b-after=true` |
| lock expiry hands over | PASS: 2 s lease, owner B acquires after 3 s |

HTTP API probe (`http-probe.sh`, daprd 1.19.3, no SDK):

| Probe | Result |
|---|---|
| binding `create` with base64 `data` | 200; the file on disk holds the **decoded raw bytes** |
| binding `get` | 200, raw bytes in the body (3000/3000 identical) |
| binding `get` / `delete` of an absent object | **500** `ERR_INVOKE_OUTPUT_BINDING` (`file not found`), not 404 |
| binding `create` of 5 MiB (6.7 MiB JSON) | **400** `ERR_MALFORMED_REQUEST: stream too large` |
| publish structured CloudEvent (`application/cloudevents+json`) | 204 |
| publish to an unknown component | 404 `ERR_PUBSUB_NOT_FOUND` |
| state get of an absent key | 204, empty body |
| save with a stale etag | 409 `ERR_STATE_SAVE` |
| save with first-write and **no etag** on an existing key | **409**: insert-only; on a new key 204 |
| delete with a stale `If-Match` | 409; delete of an absent key 204 |
| metadata | state.sqlite capabilities `ETAG, TRANSACTIONAL, TTL, KEYS_LIKE, ACTOR` |

## SDK footprint

`io.dapr:dapr-sdk:1.19.3` resolves 43 jars (`deps.txt`): gRPC 1.84, Netty, protobuf-java 3.25.5, Reactor 3.5,
OkHttp-free. Against the WAR's stock listing (`nix/stock-lib.txt`): gRPC there is 1.81 (so the SDK would force an
upgrade of every gRPC jar the WAR ships), `protobuf-java-util` is 4.34 next to `protobuf-java` 3.25, and
`reactor-core`, `dapr-sdk`, `dapr-sdk-autogen` are new. The HTTP API needs none of it: the JDK HTTP client and the
Jackson the WAR already ships.

## Verdict: VALIDATED (with constraints)

### What worked
- Every building block asked about works from JDK 25 against a self-hosted daprd with no Docker and no external
  service except redis for locks: state with etags and atomic transactions, pub/sub, blob bindings, leased locks.
- The raw HTTP API gives the same semantics as the SDK, with clean status codes for state (204 absent, 409 conflict).

### What didn't
- One request carries at most 4 MiB by default, and the SDK's own gRPC channel caps at 4 MiB even when daprd allows
  more. Blobs (artifacts of any size) cannot be a single binding call.
- Bindings report an absent object as a 500, indistinguishable from a real failure by status.

### Surprises
- First-write without an etag is an insert-only primitive: exactly what content-addressed dedupe needs.
- `bindings.localstorage` base64-decodes `data` by itself; object-store bindings need `decodeBase64` metadata.
- Lock: only `lock.redis` exists, leases only (no blocking wait, no fencing token, no reentrancy).

### Recommendation for the real build
- Talk to the sidecar over its HTTP API (JDK HttpClient + Jackson), not the SDK: no new jars, no gRPC/protobuf skew.
- Store blobs as chunks (1 MiB default; base64 makes 1 MiB about 1.4 MiB on the wire) in a binding, and keep a
  record per SHA-1 in a state store, written insert-only after all chunks: existence and dedupe come from the state
  store (clean 204/409), never from binding errors.
- Publish events as structured CloudEvents so any broker carries the same attributes.
- Locks only where a lease is acceptable (HA is not a current goal: the fork is single node).
