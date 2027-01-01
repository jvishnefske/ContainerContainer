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
| S1 | Binary store (artifact content) | binary-store-core providers (`file-system`, `cache-fs`, `blob`, `retry`) chained by `binarystore.xml`; `storage/binaries` | content-addressed by SHA-1, streams of any size | output **binding** (localstorage, S3, Azure Blob, GCS) + **state store** record | **Yes, with chunking** | provider `type="dapr"` (`DaprBinaryProvider`): 1 MiB chunks under a fresh upload id, then an insert-only record `blob-<sha1>` (dedupe); reads stream chunk by chunk; existence from the state store. Registered through `META-INF/binarystore.properties`, so it chains with `cache-fs` like any stock provider | **1 (done)** |
| S2 | Outbound events, UEM v2 | `UemV2EventDispatcher` -> `UemV2Publisher` (JFBus via `EventPublisher`, no-op in OSS) | fire-and-forget CloudEvents, topic `artifactory.mb_<entityType>` | **pub/sub** | **Yes** | `DaprUemV2Publisher`: structured CloudEvent, same topic names, partition key = subject; `artifactory.uemv2.publisher.transport=dapr` | **1 (done)** |
| S3 | Outbound events, UEM v1 and repo CUD | `UemV1EventDispatcher`, `RepoCudJfbusEventDispatcher`, `JfbusEventingService.sendEvent`, federation JFBus producer | JFBus messages, JDBC outbox (`jfbus.use.outbox.enabled`, on by default) | **pub/sub** | Yes | a Dapr `JfbusEventingService` transport behind the same switch; the JFBus outbox stays the delivery guarantee when the outbox is on (Dapr's own outbox needs the data in a Dapr state store, not in JDBC tables) | 3 |
| S4 | Node event log (`node_events`, `node_event_cursor`, `node_events_tmp`, `node_events_errors`) and storage events (`storage_events`) | `EventsDao`, `EventsServiceImpl`, `StorageEventsDao`, `NodeEventsCursorDao`, metadata/replication/GC consumers | ordered, replayable log written in the **same DB transaction** as the node change, consumed by cursors | pub/sub for fan-out | **Partial** | pub/sub is not a log: no replay, at-least-once, order only per partition. Keep the table as the source of truth (it is the transactional outbox) and add a relay that publishes each event to `pubsub` after commit; cursor consumers move to subscriptions only where replay is not needed | **3 (relay done)** |
| S5 | Persistent queues | `queue/services/PersistentQueueImpl`, `PersistentQueueCursorServiceImpl`, reduction behaviours (`EliminateEventBehavior`, `SimilarPathDedupBehavior`, ...) | DB cursors over S4 with batch dedupe | pub/sub + **workflow** | Partial | after S4's relay: consumers as subscriptions on a durable broker (Kafka, NATS JetStream); batch dedupe runs in the consumer; retries/backoff as Dapr resiliency policies | 6 |
| S6 | In-process async work | `workqueue/WorkQueueImpl`, `AsyncWorkQueueServiceImpl`, `NonBlockingOnWriteQueue`, `@Async` (43) | JVM executors, nothing persisted | none needed | n/a | stays in process: it is not persistence or inter-process messaging. Revisit only for HA fan-out (S12) | - |
| S7 | KV-shaped tables | `ConfigsDao` (`configs`: name -> blob, optimistic update on `last_modified`), `SystemStatesDao`, `TrustedKeysDao`, `TransparentRepositoryConfigDao`, `NodeMetaInfoDao`, `GridTopologyDao`, `FederatedMirrorsMetadataDao`, `TasksDao`, `WatchesDao` | single-key get/put/delete, optimistic concurrency, few scans | **state store** (etag = optimistic update, transactions for multi-key, TTL) | **Yes** | a `KvStore` seam per DAO with the JDBC implementation as default and a Dapr one (`DaprClient` state calls; etag replaces `last_modified` compare-and-set). `configs` first: it holds the config descriptor, so parity is easy to test end to end | **2: `configs`, `system_states`, `trusted_keys` done** (see "Phase 2, S7") |
| S8 | Relational core: nodes, properties, builds, stats, traffic, policies, bundles | `NodesDao` (44 queries on `nodes`), `PropertiesDao`, `BuildsDao` (14 joins), `ArtifactBundlesDao`, `StatsDao`, AQL (`storage/db/.../aql`, 369 classes) | SQL with joins, aggregates, `FOR UPDATE`, streaming result sets, multi-statement DB transactions, 5 dialects | state store query API (alpha), **bindings.postgresql** (`exec`/`query`) | **No** | The state store is key/value: its query API has no joins, aggregates, locks or cross-key transactions, and AQL compiles to joins over `nodes`, `node_props`, `archive_*` and `build_*`. The PostgreSQL binding runs one statement per call: no transaction spans two calls, no streaming, no batches, no BLOB columns, so it cannot carry the DAO layer either. Design: **the relational core stays on JDBC**; its credentials and connection settings move to a Dapr secret store (S10). A full rewrite onto a document store is a product decision, not a migration step, and is out of scope | 5 (credentials only) |
| S9 | Schema and migrations | `ddl/schema.sql`, `conversion/<db>/*.sql`, 295 converters, `MigrationStatusDao`, `DbVersionDao` | DDL per dialect | none | No | stays with S8. Dapr state stores create their own tables (`tablePrefix`) | - |
| S10 | Secrets | `master.key`, DB password in `system.yaml`, binarystore credentials (encrypted with the master key), join/signing keys | files and env | **secret store** (Kubernetes, Vault, local file) | Yes | read through `DaprClient` secrets at startup with the file as fallback; Helm maps Secrets to the Dapr Kubernetes secret store | 5 |
| S11 | Configuration | `ConstantValues` / `artifactory.system.properties`, config descriptor (in `configs`, see S7) | properties file, restart to apply | **configuration** API (Redis, PostgreSQL, Azure App Config) | Partial | overrides for `ConstantValues` with subscription to changes where a constant is read per call (most are); the descriptor follows S7 | 5 |
| S12 | Scheduled jobs | Quartz `RAMJobStore` (`META-INF/spring/scheduling.xml`), 86 job classes, `QuartzTaskHistoryDao`, `JobsDao` | in-memory schedules, history in DB | **jobs** API (needs the Dapr scheduler service), **workflow** for long runs (GC, cleanup policies, replication) | Partial | a Quartz trigger source backed by Dapr jobs (durable, fires once per cluster); long tasks as workflows with checkpoints. Self-hosted needs `scheduler` next to daprd | 6 |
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
## Phase 2, S7: KV-shaped tables on the state store

- **Seam.** Each table gets a store interface in `storage/db` that its DAO implements and its service depends on:
  `ConfigsStore` (`ConfigsServiceImpl`), `SystemStatesStore` (`ExceedingRowsViolationService`), `TrustedKeysStore`
  (`TrustedKeysServiceImpl`). `DaprKvStoresConfiguration` adds a `@Primary` Dapr implementation only when that
  table's switch says so; the JDBC DAO stays registered either way.
- **Switches**, all `jdbc` by default: `artifactory.configs.store=dapr`, `artifactory.systemStates.store=dapr`,
  `artifactory.trustedKeys.store=dapr`. Shared: `artifactory.dapr.state.store` (default `statestore`; it must support
  transactions), `artifactory.dapr.endpoint`, `artifactory.dapr.timeoutSeconds`. Helm: `dapr.stateTables` (with
  `dapr.enabled`) and `dapr.stateStore`.
- **Layout** (`storage/dapr`, `org.artifactory.dapr.state.DaprKvTable`): row `id` of table `t` is the key `t:id`; the
  key `t#index` lists the table's ids. Inserts and deletes change the row and the index in one state transaction
  guarded by the index's etag; updates change only the row, guarded by the row's etag. So the index never disagrees
  with the rows, two inserts of one id cannot both win, and scans (`findAll`, `findByAlias`, `LIKE` deletes,
  per-use-case time filters) work without the state store query API (alpha, and missing from most stores).
  `system_states` is one table per use case (`system_states.<url-encoded use case>`).
- **Optimistic update.** `ConfigsService.updateConfigIfLastModificationMatch` (the config descriptor's
  compare-and-set) compares `lastModified` in the row and writes with the row's etag; losing the etag race re-reads
  and compares again, which is what the JDBC `UPDATE ... WHERE last_modified = ?` does in one statement.
- **Parity.** `DaprKvStoresParityTest` runs one scenario per table against the Derby DAO and the Dapr store and
  requires the same observations: row counts, nulls, primary key and unique alias violations (`SQLException`),
  `NOT NULL` columns, SQL `LIKE` with `%` and `_`, binary config data, use case isolation. Sidecar failures surface as
  `SQLException`, so the services keep their JDBC error handling (`StorageException`).
- **Measured on daprd 1.19.3** (`DaprKvTableIT`): a save with an etag on an absent key is 409 `ERR_STATE_SAVE`; a lost
  etag or insert-only check inside a transaction is HTTP **500** `ERR_STATE_TRANSACTION` with "possible etag
  mismatch" in the message (not 409), and nothing of the transaction applies; a delete with an etag of an absent key
  inside a transaction fails the same way; keys with `:`, `#`, `/`, `%`, spaces round-trip path-encoded; bulk get
  answers absent keys with no `data`.
- **Limits.** A row and a table's index each travel in one sidecar request (`--max-body-size`, 4 MiB by default;
  config data is base64, so about 3 MiB of data per config). Writes do not join the caller's database transaction.
  Switching a table does not copy its rows: the Dapr table starts empty (a copy tool is follow-up work, as for S1).
  Inserts and deletes of one table contend on its index, which suits these rarely-inserted tables.

Remaining S7 tables (`TransparentRepositoryConfigDao`, `NodeMetaInfoDao`, `GridTopologyDao`,
`FederatedMirrorsMetadataDao`, `TasksDao`, `WatchesDao`) follow the same pattern.

## Phases and order

1. **S1 + S2** on Dapr, opt-in (this change).
2. **S1 parity and S7**: binary provider range reads, orphan-chunk sweep, storage info, a filestore-to-Dapr copy
   tool and a parity check on a real S3 (MinIO) + PostgreSQL state store; then `configs` (S7) on the state store
   behind a switch, then the other KV-shaped tables.
3. **S3 + S4**: UEM v1/JFBus transport on pub/sub; node/storage event relay from the outbox tables to pub/sub.
4. Flip defaults for S1/S2 once phase 2 parity evidence exists (a separate PR per seam).
5. **S10, S11, S8 credentials**: secret store and configuration API.
6. **S12, S5**: scheduled jobs on Dapr jobs/workflow (adds the scheduler service), persistent queues as
   subscriptions.
7. **S13, S14**: locks and HA messaging, only if HA becomes a goal.

The relational core (S8, S9) stays on JDBC; that is a deliberate boundary, not a gap left open.
