# Persistence and messaging on Dapr: inventory, fit and phases

Goal (owner, 2027-01-01): all persistence and messaging go through Dapr components. This document lists every
persistence and messaging seam of the fork (Artifactory OSS 7.161.26), the Dapr building block that fits each one,
what does and does not fit, and the phase that moves it. Evidence comes from spike 001
(`spikes/001-dapr-building-blocks`, daprd 1.19.3 on JDK 25, no Docker).

## Rules of the migration

- One seam at a time, each **selected by configuration** with the existing path as the default until the Dapr path
  has proven parity (tests plus a documented parity check), then the default flips in its own PR.
- The fork talks to the sidecar over Dapr's **HTTP API** (`storage/dapr`, `org.artifactory.dapr.DaprClient`:
  `HttpDaprClient` for a real sidecar, `InMemoryDaprClient` as the in-process fake). No Dapr SDK: it brings 43 jars,
  forces gRPC 1.81 to 1.84 across the WAR and mixes protobuf 3 and 4 (spike 001, "SDK footprint").
- Component **names** are the contract (`statestore`, `blobs`, `pubsub`, ...); `components/` holds the local
  (self-hosted) and Kubernetes definitions. Changing the backing service is a component change, not a code change.
- Limits that shape every design (measured): 4 MiB per sidecar request by default (`--max-body-size`), base64 for
  binding data, absent binding objects answer 500 not 404, first-write without etag is insert-only, transactions are
  all-or-nothing, locks are leases on `lock.redis` only.

## Inventory

Counts are from `main` at c43fa75 (grep over `src/main`): 6,697 Java files; 66 DAO classes; 134 classes using
`JdbcHelper`; 56 tables in `storage/db/src/main/resources/ddl/schema.sql`; 398 dialect conversion scripts for 5
databases (Derby, PostgreSQL, MySQL, Oracle, MSSQL) plus 295 converter classes; 369 AQL classes; 362 SQL `JOIN`s,
37 `GROUP BY`, 12 `FOR UPDATE`; 86 Quartz job classes; 43 `@Async` users; 14 work queue definitions; 52 in-process
caches.

| # | Seam | Where | Shape today | Dapr block | Fit | Design | Phase |
|---|---|---|---|---|---|---|---|
| S1 | Binary store (artifact content) | binary-store-core providers (`file-system`, `cache-fs`, `blob`, `retry`) chained by `binarystore.xml`; `storage/binaries` | content-addressed by SHA-1, streams of any size | output **binding** (localstorage, S3, Azure Blob, GCS) + **state store** record | **Yes, with chunking** | provider `type="dapr"` (`DaprBinaryProvider`): 1 MiB chunks under a fresh upload id, then an insert-only record `blob-<sha1>` (dedupe); reads stream chunk by chunk; existence from the state store. Registered through `META-INF/binarystore.properties`, so it chains with `cache-fs` like any stock provider. Phase 2: range reads, orphan sweep, storage info, filestore copy tool, parity run on S3 + PostgreSQL | **1, 2 (done)** |
| S2 | Outbound events, UEM v2 | `UemV2EventDispatcher` -> `UemV2Publisher` (JFBus via `EventPublisher`, no-op in OSS) | fire-and-forget CloudEvents, topic `artifactory.mb_<entityType>` | **pub/sub** | **Yes** | `DaprUemV2Publisher`: structured CloudEvent, same topic names, partition key = subject; `artifactory.uemv2.publisher.transport=dapr` | **1 (done)** |
| S3 | Outbound events, UEM v1 and repo CUD | `UemV1EventDispatcher`, `RepoCudJfbusEventDispatcher`, `JfbusEventingService.sendEvent`, federation JFBus producer | JFBus messages, JDBC outbox (`jfbus.use.outbox.enabled`, on by default) | **pub/sub** | Yes | a Dapr `JfbusEventingService` transport behind the same switch; the JFBus outbox stays the delivery guarantee when the outbox is on (Dapr's own outbox needs the data in a Dapr state store, not in JDBC tables) | 3 |
| S4 | Node event log (`node_events`, `node_event_cursor`, `node_events_tmp`, `node_events_errors`) and storage events (`storage_events`) | `EventsDao`, `EventsServiceImpl`, `StorageEventsDao`, `NodeEventsCursorDao`, metadata/replication/GC consumers | ordered, replayable log written in the **same DB transaction** as the node change, consumed by cursors | pub/sub for fan-out | **Partial** | pub/sub is not a log: no replay, at-least-once, order only per partition. Keep the table as the source of truth (it is the transactional outbox) and add a relay that publishes each event to `pubsub` after commit; cursor consumers move to subscriptions only where replay is not needed | **3 (relay done)** |
| S5 | Persistent queues | `queue/services/PersistentQueueImpl`, `PersistentQueueCursorServiceImpl`, reduction behaviours (`EliminateEventBehavior`, `SimilarPathDedupBehavior`, ...) | DB cursors over S4 with batch dedupe | pub/sub + **workflow** | Partial | after S4's relay: consumers as bulk subscriptions on a durable broker (Kafka, NATS JetStream); batch dedupe runs in the consumer (`DedupingQueueConsumer`: done markers per CloudEvent id, the queue's reduction behaviour per batch); retries/backoff as Dapr resiliency policies | **6 (consumer done; wiring after S4)** |
| S6 | In-process async work | `workqueue/WorkQueueImpl`, `AsyncWorkQueueServiceImpl`, `NonBlockingOnWriteQueue`, `@Async` (43) | JVM executors, nothing persisted | none needed | n/a | stays in process: it is not persistence or inter-process messaging. Revisit only for HA fan-out (S12) | - |
| S7 | KV-shaped tables | `ConfigsDao` (`configs`: name -> blob, optimistic update on `last_modified`), `SystemStatesDao`, `TrustedKeysDao`, `TransparentRepositoryConfigDao`, `NodeMetaInfoDao`, `GridTopologyDao`, `FederatedMirrorsMetadataDao`, `TasksDao`, `WatchesDao` | single-key get/put/delete, optimistic concurrency, few scans | **state store** (etag = optimistic update, transactions for multi-key, TTL) | **Yes** | a `KvStore` seam per DAO with the JDBC implementation as default and a Dapr one (`DaprClient` state calls; etag replaces `last_modified` compare-and-set). `configs` first: it holds the config descriptor, so parity is easy to test end to end | 2 |
| S8 | Relational core: nodes, properties, builds, stats, traffic, policies, bundles | `NodesDao` (44 queries on `nodes`), `PropertiesDao`, `BuildsDao` (14 joins), `ArtifactBundlesDao`, `StatsDao`, AQL (`storage/db/.../aql`, 369 classes) | SQL with joins, aggregates, `FOR UPDATE`, streaming result sets, multi-statement DB transactions, 5 dialects | state store query API (alpha), **bindings.postgresql** (`exec`/`query`) | **No** | The state store is key/value: its query API has no joins, aggregates, locks or cross-key transactions, and AQL compiles to joins over `nodes`, `node_props`, `archive_*` and `build_*`. The PostgreSQL binding runs one statement per call: no transaction spans two calls, no streaming, no batches, no BLOB columns, so it cannot carry the DAO layer either. Design: **the relational core stays on JDBC**; its credentials and connection settings move to a Dapr secret store (S10). A full rewrite onto a document store is a product decision, not a migration step, and is out of scope | 5 (credentials only) |
| S9 | Schema and migrations | `ddl/schema.sql`, `conversion/<db>/*.sql`, 295 converters, `MigrationStatusDao`, `DbVersionDao` | DDL per dialect | none | No | stays with S8. Dapr state stores create their own tables (`tablePrefix`) | - |
| S10 | Secrets | `master.key`, DB password in `system.yaml`, binarystore credentials (encrypted with the master key), join/signing keys | files and env | **secret store** (Kubernetes, Vault, local file) | Yes | read through `DaprClient` secrets at startup with the file as fallback; Helm maps Secrets to the Dapr Kubernetes secret store | 5 |
| S11 | Configuration | `ConstantValues` / `artifactory.system.properties`, config descriptor (in `configs`, see S7) | properties file, restart to apply | **configuration** API (Redis, PostgreSQL, Azure App Config) | Partial | overrides for `ConstantValues` with subscription to changes where a constant is read per call (most are); the descriptor follows S7 | 5 |
| S12 | Scheduled jobs | Quartz `RAMJobStore` (`META-INF/spring/scheduling.xml`), 86 job classes, `QuartzTaskHistoryDao`, `JobsDao` | in-memory schedules, history in DB | **jobs** API (needs the Dapr scheduler service), **workflow** for long runs (GC, cleanup policies, replication) | Partial | a Quartz trigger source backed by Dapr jobs (durable, fires once per cluster); long tasks as checkpointed workflows on the state store (Dapr Workflow itself needs an SDK worker). Self-hosted needs `scheduler` next to daprd | **6 (GC and trash cleanup done, opt-in)** |
| S13 | Distributed locks | `LockingProvider` (`jvm` default, `db`, `optimistic`), `LockServiceImpl`, `DbDistributeLocksDao` (`distributed_locks`), `BlockingLockDao` (`FOR UPDATE`) | JVM locks single node; DB locks in HA | **distributed lock** API | Partial | a `dapr` `LockingProviderTypeEnum` value: leases (`expiryInSeconds`) with polling; no blocking wait, no fencing token, no reentrancy, only `lock.redis` (spike 001). Row locks (`FOR UPDATE`) stay in S8. Only matters for HA: the fork is single node (embedded access) | 7 |
| S14 | HA node messaging | `HaAddon`/`HaCommonAddon` propagation, `artifactory_servers` heartbeat (`ArtifactoryServersDao`) | Pro-only in upstream; OSS refuses replicas > 1 (Helm guard) | **service invocation**, pub/sub, **actors** for singletons | Partial | only if HA becomes a goal: heartbeat in a state store with TTL, propagation over pub/sub, singleton jobs as actors | 7 |
| S15 | Caches | Guava/Caffeine caches (52 classes), `StorageCacheDao` | in-process, rebuilt on start | state store with TTL | n/a | stay in process (not persistence); a shared cache only with HA (S14) | - |
| S16 | Webhooks / outbound HTTP notifications | none in OSS (Pro feature) | - | output binding `bindings.http` | n/a | nothing to migrate | - |

## Phase 1 (this change)

- `storage/dapr` (`containercontainer-dapr` jar, added next to the stock jars by the overlay): `DaprClient`,
  `HttpDaprClient`, `InMemoryDaprClient`, `DaprBinaryProvider` (S1), `DaprEventPublisher` + `CloudEvent`.
- `backend/core`: `DaprUemV2Publisher` and its configuration (S2). The JFBus and no-op publishers keep their
  conditions, so exactly one `UemV2Publisher` exists in every combination.
- Selection, defaults unchanged:
  - binary store: `binarystore.xml` with `<provider id="dapr" type="dapr"/>` (optionally behind `cache-fs`);
    parameters in `DaprBinaryProvider`'s Javadoc. The stock chains stay the default.
  - events: `artifactory.uemv2.publisher.enabled=true` and `artifactory.uemv2.publisher.transport=dapr`
    (`artifactory.uemv2.dapr.pubsub`, default `pubsub`). Default transport: `jfbus`.
- `components/local` (sqlite, localstorage, in-memory) and `components/kubernetes` (PostgreSQL, S3, Kafka examples).
- Helm: `dapr.enabled` adds the sidecar annotations (`dapr.io/enabled`, `app-id`, `max-body-size`, `log-level`,
  `config`); `dapr.eventsPubsub` turns on UEM v2 over Dapr. Nothing Dapr-related renders by default.
- Tests: fakes over real HTTP (`FakeDaprdServer`) plus `*IT` against a real daprd 1.19.3 (`-Pdapr-it
  -Ddaprd.path=...`), which also enforces the module's line coverage floor; CI job `dapr` in `ci.yml`.

Known limits of the phase 1 binary provider, for phase 2: no range reads (a ranged read streams from the first
chunk), no storage statistics (`getStorageInfo` is unbounded), no file listing for the binary store's
consistency tools, and orphan chunks are possible if the process dies between the chunk writes and the record
insert (the record is never written, so content is never served incomplete; a sweep is phase 2).

## S4: node and storage event relay

The tables stay the transactional outbox and the source of truth; nothing writes to them differently and every
cursor consumer (replication, metadata, GC queues, `node_event_cursor`) keeps reading them. A relay per table reads
committed rows after its cursor, publishes each as a structured CloudEvent, and then saves the cursor in the Dapr
state store, so delivery is at least once, in id order, after commit.

- `storage/dapr`: `org.artifactory.dapr.relay.OutboxRelay` (cursor `outbox-relay-<name>` as `{"eventId":N}` in the
  state store, batches, settle time, scheduled runs) over an `OutboxSource`.
- `backend/core` `org.artifactory.event.relay`: `NodeEventsOutboxSource` (reads through `EventsService`, the same
  reads the log's consumers use) and `StorageEventsOutboxSource` (reads `StorageEventsDao` without the GC delay
  filter), wired by `DaprEventRelayConfiguration`.
- Switch: `artifactory.dapr.eventRelay.enabled=true` (off by default); per table
  `artifactory.dapr.eventRelay.nodeEvents.enabled` / `.storageEvents.enabled`; other properties in
  `DaprEventRelayConfiguration`'s Javadoc. Helm: `dapr.eventRelayPubsub` (with `dapr.enabled`) and
  `dapr.eventRelayStatestore` (default `statestore`).

| Table | Topic | CloudEvent `id` / `type` / `subject` | Partition key |
|---|---|---|---|
| `node_events` | `artifactory.node_events` | `node_events-<eventId>` / `artifactory.node.<create,update,delete,props,...>` / node path | repository key |
| `storage_events` | `artifactory.storage_events` | `storage_events-<eventId>` / `artifactory.storage.<type>` / `sha1/<sha1>` | SHA-1 |

Every event carries the `sequence` extension (the row's event id); `data` holds the row's columns. Subscribers
dedupe on `id`: a crash or publish failure between publishing and saving the cursor republishes from the last saved
cursor.

Ordering and loss, from how the code writes and consumes the tables:

- `node_events` gets its ids in the shift from `node_events_tmp`, which runs under a cluster lock in one
  transaction, so ids commit in order and polling by id misses nothing. A new relay starts after the newest event
  (`startFrom=latest`, default) or at the oldest retained one (`earliest`). A relay stopped for longer than the
  event log's retention (`EventsLogCleanUpService`) does not see the rows deleted meanwhile.
- `storage_events` takes ids from a sequence at insert time, so transactions can commit out of id order; rows
  younger than `storageEvents.settleMillis` (5 s) wait for the next pass. The GC consumer deletes a row only after
  `gc.eventsCleanup.delayMillis` (20 min by default) and after handling it, so the relay, polling every 2 s, sees each
  row first unless it is stopped for longer than that delay. The table holds only pending GC work, so a new relay
  reads all of it.
- One relay per table across the deployment: the cursor is last-write-wins. The fork runs single node (S14).

Default flip (after parity): the relay changes no existing behaviour, so parity is the consumers' side; each
cursor consumer moves to a subscription only where it needs no replay (S5).

## Phase 6: scheduled jobs (S12) and persistent queues (S5)

Measured against the 1.19.3 scheduler and daprd (`DaprJobsIT` re-checks each point):

- Jobs: `POST /v1.0/jobs/<name>` (`schedule`, `dueTime`, `repeats`, `ttl`, `data`; `overwrite: true` replaces, a
  duplicate name without it answers 409 AlreadyExists); `GET` of an unknown job answers **500**
  `DAPR_SCHEDULER_GET_JOB` (NotFound), not 404; `DELETE` of an unknown job is 204. A trigger is
  `POST /job/<name>` on the app port with the job's data as the body; a non-2xx answer is retried by the default
  failure policy (3 more times, 1 s apart). One-shot jobs disappear after firing. Jobs survive a daprd restart (they
  live in the scheduler's etcd).
- Cron: exactly six fields, seconds first; `?`, names and steps work; days of the week are 0-6 from Sunday; no `L`,
  `W`, `#` or year; a Quartz bare `/4` must be written `0/4`. `QuartzCron` translates or refuses.
- With `--app-port` set, `/v1.0/healthz` answers 500 until the application listens, while
  `/v1.0/healthz/outbound` answers 204 and state, bindings and pub/sub already work; `HttpDaprClient.isHealthy` uses
  the outbound check, so the binary provider stays accessible while Artifactory is still starting.
- Bulk subscriptions work on `pubsub.in-memory` through Dapr's default bulker (one entry per batch there; real
  batches need a broker with native bulk support such as Kafka); each entry is answered SUCCESS, RETRY or DROP.
- State: an etag together with first-write concurrency is compare-and-set (stale or absent key: 409);
  `metadata.ttlInSeconds` expires the entry on `state.sqlite`.

What moved (storage/dapr and backend/core; Quartz stays the default):

- `DaprClient` jobs API, compare-and-set/ttl saves; `DaprAppChannel`, the application channel daprd calls (a JDK
  HTTP server on loopback, not the servlet container: daprd's fixed root paths would collide with the
  `/artifactory` context and its filters); `CheckpointedWorkflows`, runs whose state lives in the state store
  (claim by etag, lease, checkpoint per step, takeover after a crash).
- `artifactory.scheduler.transport=dapr` (`DaprSchedulingConfiguration`; properties in its Javadoc, app channel
  port 3001 by default): the binaries GC (the descriptor's cron) and the trash cleanup GC (its interval) become
  Dapr jobs `artifactory-binaries-gc` and `artifactory-trash-binaries-cleanup-gc`; each trigger runs a workflow
  whose step starts the unchanged Quartz command through the task service and waits, so the command's conflict
  rules still apply. A cron Dapr cannot express, or an unreachable sidecar, keeps that task on Quartz (and deletes a
  Dapr job left from an earlier schedule). Helm: `dapr.scheduledJobs=true` (with `dapr.enabled`) sets the
  properties and `dapr.io/app-port`; the cluster's control plane provides `dapr-scheduler-server`.
- Self-hosted: run `scheduler` next to daprd (embedded etcd; `--etcd-data-dir` on persistent storage) and start
  daprd with `--scheduler-host-address` and `--app-port 3001`.
- S5: `DedupingQueueConsumer` is the consumer side of a queue as a bulk subscription; it dedupes on the CloudEvent
  `id` the S4 relay sets (`node_events-<eventId>`). No queue is wired to it yet: each `PersistentQueueImpl` consumer
  moves onto `artifactory.node_events` in its own change, with a parity check against its DB cursor, and only where
  it needs no replay (see S4 above).

Not moved, deliberately: the other 84 Quartz job classes (they stay on Quartz until each has a parity check: most
are short, per-node housekeeping that gains nothing from a cluster-wide durable schedule); GC internals are not split
into finer workflow steps (the run is one idempotent step today; finer checkpoints need GC itself to expose
resumable stages).
## Phase 2, S1 parity (binary provider)

The storage logic moved into `DaprBlobStore` (no binary-store-core dependency), which `DaprBinaryProvider` and the
operator tool `DaprBinstoreTool` share. Still opt-in: `type="dapr"` in binarystore.xml; the stock chains stay the
default until the default flips in its own PR.

- **Range reads.** `skip` moves over whole chunks without fetching them, so Artifactory's own range handling
  (skip, then limit) fetches only the chunks it sends. With `artifactory.cloud.binary.store.range.support.enabled`
  a single `Range: bytes=a-b` (no `If-Range`, no multi-range) gets a `RangeAwareInputStream` that starts at the
  chunk holding byte `a`, as the stock cloud providers do.
- **Orphan sweep.** Each upload writes `upload-<id>` (start time) before its first chunk and the SHA-1 before the
  record insert. `DaprBinstoreTool sweep [--grace-hours 24] [--dry-run]` lists the binding (S3 `list` with
  paging, or localstorage's full listing), groups chunks by upload id, and deletes the chunks of uploads that no
  record points at and that are older than the grace period. Chunks without an upload record (phase 1 data,
  another prefix) are counted as unowned and never deleted. Run it from a CronJob next to the sidecar.
- **Storage info.** A `usage` record (bytes, binaries) is updated with etag compare-and-set on every add and
  delete; `getStorageInfo` reports it against `maxSizeBytes` (unbounded by default). `trackUsage=false` turns it
  off (unbounded info, one state write less per upload).
- **Filestore to Dapr.** `DaprBinstoreTool copy --filestore <dir>` copies a `file-system` provider's
  `<xx>/<sha1>` files into Dapr (parallel, resumable: binaries already stored are skipped; files whose content
  does not hash to their name are reported, not copied); `verify --filestore <dir> [--content]` is the parity
  check (every binary present, same length, and with `--content` the same SHA-1 when read back).
  `java -cp 'WEB-INF/lib/*' org.artifactory.dapr.binstore.DaprBinstoreTool ...` runs it with the WAR's jars.
- **Found by the parity run:** state.postgresql answers an insert-only write of an existing key with HTTP 500
  `ERR_STATE_SAVE` "no item was updated", not the 409 state.sqlite answers. Phase 1 would have failed every
  duplicate upload on PostgreSQL; a failed insert now re-reads the record and treats an existing one as the
  duplicate (or as its own write after a timeout).

Parity evidence (`storage/dapr` `DaprParityIT`, CI job `dapr`): daprd 1.19.3 with `components/parity`
(`state.postgresql` v2 on PostgreSQL 17, `bindings.aws.s3` on MinIO, both throwaway loopback processes from the
flake's nixpkgs) against the stock `file-system` provider: the same seven binaries (0 B to 5 MiB + 17) give equal
SHA-1/SHA-256/MD5/length, existence and content; five ranged reads equal the same bytes of the full content;
duplicate upload and delete behave the same and leave no objects behind; the stock filestore copied with the tool
verifies byte for byte; the sweep removes a planted orphan through the real (paged) S3 listing and leaves every
live binary readable. MinIO is abandoned upstream and marked insecure in nixpkgs; the component is plain S3, so
the same run applies to any S3 API.

Live server (2027-01-01): the minimal image's Artifactory (`nix build .#oci`, run from the Nix store with its
launcher) with binarystore.xml `<provider id="dapr" type="dapr">` (keyMetadata `key`, decodeBase64, prefix
`live/`) and daprd 1.19.3 on the same parity components: starts in about 50 s and logs the provider; a 3 MiB + 5
deploy writes 4 chunk objects to S3 and one `blob-` record to PostgreSQL; download round trips by SHA-256; with
`artifactory.cloud.binary.store.range.support.enabled=true` a `Range: bytes=1048570-1048600` answers 206 with the
right 31 bytes (this run found that Artifactory only trusts a ranged stream whose `available()` is positive before
the first read); a second deploy of the same content adds no objects; the content survives a JVM restart. The
storage summary of a non-filesystem chain reads "Filesystem storage is not used", as for the stock S3 providers
(`getStorageInfo` serves the binary store, not that page).

## Phases and order

1. **S1 + S2** on Dapr, opt-in (this change).
2. **S1 parity and S7**: binary provider range reads, orphan-chunk sweep, storage info, a filestore-to-Dapr copy
   tool and a parity check on a real S3 (MinIO) + PostgreSQL state store; then `configs` (S7) on the state store
   behind a switch, then the other KV-shaped tables.
3. **S3 + S4**: UEM v1/JFBus transport on pub/sub; node/storage event relay from the outbox tables to pub/sub.
4. Flip defaults for S1/S2 once phase 2 parity evidence exists (a separate PR per seam).
5. **S10, S11, S8 credentials**: secret store and configuration API.
6. **S12, S5**: scheduled jobs on Dapr jobs/workflow (adds the scheduler service), persistent queues as
   subscriptions. Done for GC and trash cleanup (opt-in) and the queue consumer; see "Phase 6" above.
7. **S13, S14**: locks and HA messaging, only if HA becomes a goal.

The relational core (S8, S9) stays on JDBC; that is a deliberate boundary, not a gap left open.
