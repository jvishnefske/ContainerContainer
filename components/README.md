# Dapr components

Dapr component definitions for the fork's Dapr seams (see `docs/dapr-migration.md`). Component names are the
contract with the code: `statestore` and `blobs` back the `dapr` binary provider (binarystore.xml parameters
`stateStore` and `binding`), `pubsub` carries UEM v2 events (`artifactory.uemv2.dapr.pubsub`). Swap a component's
`type` and `metadata` to change the backing service; the Artifactory side does not change.

- `local/`: self-hosted, no external service: `state.sqlite`, `bindings.localstorage` and `pubsub.in-memory` under
  `/var/opt/jfrog/artifactory/data/dapr`. Used by the real-daprd tests (`storage/dapr`, `*IT`) with the path
  rewritten to a temp directory, and by `daprd --resources-path components/local` next to a local server.
- `parity/`: the S1 parity run (`storage/dapr` `DaprParityIT`): `state.postgresql` and `bindings.aws.s3` against a
  throwaway PostgreSQL and MinIO on loopback; the `@...@` placeholders (port, endpoint, bucket, per-run random
  credentials) are filled in by the test.
- `kubernetes/`: examples for a cluster with the Dapr control plane: PostgreSQL state store, S3 binding and Kafka
  pub/sub, with every credential from a Kubernetes Secret (no secret values in this repository). Pair them with the
  Helm chart's `dapr.enabled=true`.

Scheduled jobs (`artifactory.scheduler.transport=dapr`) also need the Dapr scheduler service: on Kubernetes the
control plane's `dapr-scheduler-server`; self-hosted, the `scheduler` binary of the same Dapr release next to daprd
(`daprd --scheduler-host-address 127.0.0.1:50006 --app-port 3001`). Workflow checkpoints go to `statestore`.

Limits measured in spike 001 (`spikes/001-dapr-building-blocks`): one sidecar request carries at most
`--max-body-size` (4 MiB by default; Helm annotation `dapr.io/max-body-size`) and binding data travels base64
encoded, so the binary provider writes content in 1 MiB chunks (`chunkSize`).
