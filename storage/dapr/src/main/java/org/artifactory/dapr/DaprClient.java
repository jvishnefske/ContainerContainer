package org.artifactory.dapr;

import java.util.List;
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

    /** daprd's error code for a failed state transaction, a lost etag check included (with HTTP 500). */
    String TRANSACTION_ERROR = "ERR_STATE_TRANSACTION";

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

    /*
     * The three calls below (etag save, bulk get, transactions) came with the KV tables (S7). Both real clients
     * implement them; the defaults only keep narrow test doubles that never use them compiling.
     */

    /**
     * Stores {@code valueJson} under {@code key} only when the stored entry still has {@code etag} (optimistic
     * update). An absent key never matches (daprd answers 409 ERR_STATE_SAVE).
     *
     * @throws DaprEtagMismatchException when the key is absent or its etag changed
     */
    default void saveState(String store, String key, String valueJson, String etag) {
        throw new UnsupportedOperationException(getClass().getName() + " has no etag saves");
    }

    /** The entries stored under {@code keys}, in the order of {@code keys}; absent keys are left out. */
    default List<StateEntry> getBulkState(String store, List<String> keys) {
        throw new UnsupportedOperationException(getClass().getName() + " has no bulk reads");
    }

    /**
     * Applies {@code operations} as one state transaction: all of them or none. The store must support
     * transactions (state.sqlite and state.postgresql do).
     * <p>
     * daprd reports a lost etag or insert check inside a transaction as HTTP 500 {@code ERR_STATE_TRANSACTION}
     * with "possible etag mismatch" in the message (measured on 1.19.3), not as 409; this client maps it to
     * {@link DaprEtagMismatchException}.
     *
     * @throws DaprEtagMismatchException when any operation's etag or insert check fails (nothing was applied)
     */
    default void transact(String store, List<StateOperation> operations) {
        throw new UnsupportedOperationException(getClass().getName() + " has no state transactions");
    }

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

    /** True when the sidecar answers and its components are initialised. */
    boolean isHealthy();
}
