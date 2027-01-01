package org.artifactory.dapr.binstore;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.DaprJob;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.StateEntry;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** Delegates to an {@link InMemoryDaprClient}, failing or interfering where a test asks it to. */
final class FaultyDaprClient implements DaprClient {
    final InMemoryDaprClient delegate;
    private final AtomicInteger creates = new AtomicInteger();
    int failCreateNumber = -1;
    boolean failInsert;
    boolean insertSucceedsThenFails;
    boolean failGet;
    String failGetPrefix;
    boolean failSave;
    String failSavePrefix;
    boolean failDeleteChunks;
    boolean failDeleteState;
    boolean failList;
    int usageConflicts;
    boolean rewriteBeforeDelete;

    FaultyDaprClient(InMemoryDaprClient delegate) {
        this.delegate = delegate;
    }

    @Override
    public Optional<StateEntry> getState(String store, String key) {
        if (failGet || failGetPrefix != null && key.startsWith(failGetPrefix)) {
            throw new DaprException("sidecar unreachable", null);
        }
        return delegate.getState(store, key);
    }

    @Override
    public void saveState(String store, String key, String valueJson) {
        if (failSave || failSavePrefix != null && key.startsWith(failSavePrefix)) {
            throw new DaprException("state store down", 500, "ERR_STATE_SAVE");
        }
        delegate.saveState(store, key, valueJson);
    }

    @Override
    public void insertState(String store, String key, String valueJson) {
        if (failInsert && key.contains("blob-")) {
            throw new DaprException("state store down", 500, "ERR_STATE_SAVE");
        }
        if (insertSucceedsThenFails && key.contains("blob-")) {
            delegate.insertState(store, key, valueJson);
            throw new DaprException("timeout after the write committed", -1, null);
        }
        delegate.insertState(store, key, valueJson);
    }

    @Override
    public void saveState(String store, String key, String valueJson, String etag, Duration ttl) {
        if (usageConflicts > 0 && etag != null) {
            usageConflicts--;
            throw new DaprEtagMismatchException("possible etag mismatch", "ERR_STATE_SAVE");
        }
        delegate.saveState(store, key, valueJson, etag, ttl);
    }

    @Override
    public void scheduleJob(String name, DaprJob job, boolean overwrite) {
        delegate.scheduleJob(name, job, overwrite);
    }

    @Override
    public Optional<DaprJob> getJob(String name) {
        return delegate.getJob(name);
    }

    @Override
    public void deleteJob(String name) {
        delegate.deleteJob(name);
    }

    @Override
    public void deleteState(String store, String key, String etag) {
        if (failDeleteState) {
            throw new DaprException("state store down", 500, "ERR_STATE_DELETE");
        }
        if (rewriteBeforeDelete && key.contains("blob-")) {
            StateEntry current = delegate.getState(store, key).orElseThrow();
            delegate.saveState(store, key, current.valueJson());
        }
        delegate.deleteState(store, key, etag);
    }

    @Override
    public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
        if (operation.equals("create") && creates.incrementAndGet() == failCreateNumber) {
            throw new DaprException("binding full", 500, "ERR_INVOKE_OUTPUT_BINDING");
        }
        if (operation.equals("delete") && failDeleteChunks) {
            throw new DaprException("binding read-only", 500, "ERR_INVOKE_OUTPUT_BINDING");
        }
        return delegate.invokeBinding(binding, operation, data, metadata);
    }

    @Override
    public byte[] invokeBindingJson(String binding, String operation, String dataJson, Map<String, String> metadata) {
        if (failList) {
            throw new DaprException("binding unreachable", null);
        }
        return delegate.invokeBindingJson(binding, operation, dataJson, metadata);
    }

    @Override
    public void publish(String pubsub, String topic, byte[] body, String contentType, Map<String, String> metadata) {
        delegate.publish(pubsub, topic, body, contentType, metadata);
    }

    @Override
    public boolean isHealthy() {
        return delegate.isHealthy();
    }
}
