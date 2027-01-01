package org.artifactory.dapr;

import java.util.Collection;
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
     * Publishes one message. {@code contentType} {@code application/cloudevents+json} sends a CloudEvent as is;
     * other types are wrapped in a CloudEvent by the sidecar. {@code metadata} becomes the publish request metadata
     * (for example {@code partitionKey} for Kafka).
     */
    void publish(String pubsub, String topic, byte[] body, String contentType, Map<String, String> metadata);

    /**
     * Reads one secret: a map of its keys to values. A single-valued secret answers one entry named like the secret;
     * a Kubernetes Secret or a {@code multiValued} local file secret answers all its keys.
     *
     * @throws DaprException when the secret or the store does not exist (daprd answers 500 {@code ERR_SECRET_GET}
     *                       and 401 {@code ERR_SECRET_STORE_NOT_FOUND}) or the store fails
     */
    Map<String, String> getSecret(String store, String name);

    /**
     * Reads configuration items: key to value. Absent keys are left out of the result; an empty {@code keys} reads
     * every item of the store.
     *
     * @throws DaprException when the store does not exist (400 {@code ERR_CONFIGURATION_STORE_NOT_FOUND}) or fails
     */
    Map<String, String> getConfiguration(String store, Collection<String> keys);

    /** True when the sidecar answers and its components are initialised. */
    boolean isHealthy();
}
