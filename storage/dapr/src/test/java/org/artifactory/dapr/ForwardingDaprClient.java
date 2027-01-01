package org.artifactory.dapr;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/** Delegates every call; tests override the calls they make fail or interfere with. */
public class ForwardingDaprClient implements DaprClient {

    protected final DaprClient delegate;

    public ForwardingDaprClient(DaprClient delegate) {
        this.delegate = delegate;
    }

    @Override
    public Optional<StateEntry> getState(String store, String key) {
        return delegate.getState(store, key);
    }

    @Override
    public void saveState(String store, String key, String valueJson) {
        delegate.saveState(store, key, valueJson);
    }

    @Override
    public void insertState(String store, String key, String valueJson) {
        delegate.insertState(store, key, valueJson);
    }

    @Override
    public void saveState(String store, String key, String valueJson, String etag, Duration ttl) {
        delegate.saveState(store, key, valueJson, etag, ttl);
    }

    @Override
    public void deleteState(String store, String key, String etag) {
        delegate.deleteState(store, key, etag);
    }

    @Override
    public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
        return delegate.invokeBinding(binding, operation, data, metadata);
    }

    @Override
    public void publish(String pubsub, String topic, byte[] body, String contentType, Map<String, String> metadata) {
        delegate.publish(pubsub, topic, body, contentType, metadata);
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
    public boolean isHealthy() {
        return delegate.isHealthy();
    }
}
