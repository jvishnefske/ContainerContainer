# Dapr components

Dapr component definitions for the fork's Dapr seams (see `docs/dapr-migration.md`). Component names are the
contract with the code: `statestore` and `blobs` back the `dapr` binary provider (binarystore.xml parameters
`stateStore` and `binding`), `pubsub` carries UEM v2 events (`artifactory.uemv2.dapr.pubsub`). Swap a component's
`type` and `metadata` to change the backing service; the Artifactory side does not change.

- `local/`: self-hosted, no external service: `state.sqlite`, `bindings.localstorage`, `pubsub.in-memory` and
  `secretstores.local.file` (`secretstore`, `secrets.json`, the secrets of `shared.dapr.secrets.store`) under
  `/var/opt/jfrog/artifactory/data/dapr`. Used by the real-daprd tests (`storage/dapr`, `*IT`) with the path
  rewritten to a temp directory, and by `daprd --resources-path components/local` next to a local server.
- `redis/`: `configuration.redis` (`configstore`, the system property overrides of
  `shared.dapr.configuration.store`); Dapr has no configuration store without an external service.
- `kubernetes/`: examples for a cluster with the Dapr control plane: PostgreSQL state store, S3 binding, Kafka
  pub/sub and PostgreSQL configuration store, with every credential from a Kubernetes Secret (no secret values in
  this repository); the fork's own secrets come from Dapr's built-in `kubernetes` secret store. Pair them with the
  Helm chart's `dapr.enabled=true`.

Limits measured in spike 001 (`spikes/001-dapr-building-blocks`): one sidecar request carries at most
`--max-body-size` (4 MiB by default; Helm annotation `dapr.io/max-body-size`) and binding data travels base64
encoded, so the binary provider writes content in 1 MiB chunks (`chunkSize`).
