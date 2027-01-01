package org.artifactory.dapr;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * The Dapr building blocks the fork uses, as a narrow interface. {@link HttpDaprClient} talks to a real sidecar over
 * its HTTP API; {@link InMemoryDaprClient} is an in-process fake with the same semantics for unit tests and for
 * running without a sidecar.
 * <p>
 * Semantics follow Dapr (measured against daprd 1.19.3, see spikes/001-dapr-building-blocks):
 * <ul>
 *     <li>state values are JSON documents; every read returns the entry's etag;</li>
 *     <li>{@link #insertState} is Dapr's first-write concurrency with no etag: it succeeds only when the key is
 *     absent and otherwise throws {@link DaprEtagMismatchException};</li>
 *     <li>{@link #deleteState} with an etag deletes only when the etag still matches; deleting an absent key is a
 *     no-op;</li>
 *     <li>binding data travels base64-encoded and the output binding decodes it (bindings.localstorage does so on its
 *     own; object-store bindings need their {@code decodeBase64} metadata, which callers pass in the metadata);</li>
 *     <li>one sidecar request carries at most {@code --max-body-size} bytes (4 MiB by default), so callers chunk
 *     large payloads.</li>
 * </ul>
 */
public interface DaprClient {

    /** The entry stored under {@code key}, or empty when the key is absent. */
    Optional<StateEntry> getState(String store, String key);

    /** Stores {@code valueJson} under {@code key} (last write wins). */
    void saveState(String store, String key, String valueJson);

    /**
     * Stores {@code valueJson} under {@code key} only when the key is absent.
     *
     * @throws DaprEtagMismatchException when the key already exists
     */
    void insertState(String store, String key, String valueJson);

    /**
     * Stores {@code valueJson} under {@code key} with optional compare-and-set and expiry.
     * <ul>
     *     <li>{@code etag} non-null: the write happens only while the stored etag still equals it (first-write
     *     concurrency with an etag); a stale etag, or an absent key, throws {@link DaprEtagMismatchException};</li>
     *     <li>{@code etag} null: last write wins, like {@link #saveState(String, String, String)};</li>
     *     <li>{@code ttl} non-null: the store drops the entry after that time ({@code ttlInSeconds}, whole seconds,
     *     at least one).</li>
     * </ul>
     */
    void saveState(String store, String key, String valueJson, String etag, Duration ttl);

    /**
     * Deletes {@code key}. With a non-null {@code etag} the delete happens only if the stored etag still matches.
     *
     * @throws DaprEtagMismatchException when {@code etag} no longer matches
     */
    void deleteState(String store, String key, String etag);

    /**
     * Invokes an output binding operation ({@code create}, {@code get}, {@code delete}, ...).
     *
     * @return the raw response body (empty when the operation returns none)
     */
    byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata);

    /**
     * Invokes an output binding operation whose {@code data} is a JSON document rather than bytes (for example the
     * {@code list} request of bindings.aws.s3: {@code {"prefix": ..., "maxResults": ..., "marker": ...}}).
     *
     * @param dataJson the request data as JSON, or null for none
     * @return the raw response body (empty when the operation returns none)
     */
    default byte[] invokeBindingJson(String binding, String operation, String dataJson,
                                     Map<String, String> metadata) {
        throw new UnsupportedOperationException("this client has no JSON binding operations (" + operation + ")");
    }

    /**
     * Publishes one message. {@code contentType} {@code application/cloudevents+json} sends a CloudEvent as is;
     * other types are wrapped in a CloudEvent by the sidecar. {@code metadata} becomes the publish request metadata
     * (for example {@code partitionKey} for Kafka).
     */
    void publish(String pubsub, String topic, byte[] body, String contentType, Map<String, String> metadata);

    /**
     * Schedules a job with the Dapr scheduler service (the jobs API; daprd needs {@code --scheduler-host-address}).
     * The scheduler stores it durably and calls the application back on {@code POST /job/<name>} at every trigger,
     * once per application id, not once per replica.
     *
     * @param overwrite replace a job of the same name; without it an existing name throws
     *                  {@link DaprJobExistsException}
     */
    void scheduleJob(String name, DaprJob job, boolean overwrite);

    /** The job scheduled under {@code name}, or empty when there is none (a one-shot job is gone once it ran). */
    Optional<DaprJob> getJob(String name);

    /** Deletes the job {@code name}; deleting an absent job is a no-op. */
    void deleteJob(String name);

    /**
     * True when the sidecar answers and its components are initialised (daprd's outbound health: it does not wait for
     * the application channel).
     */
    boolean isHealthy();
}
