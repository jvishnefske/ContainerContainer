package org.artifactory.dapr;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-process {@link DaprClient} with the semantics daprd 1.19 showed in spike 001 for state.sqlite,
 * bindings.localstorage and pubsub.in-memory: etag per state version, insert-only first-write, etag-checked deletes,
 * binding objects keyed by one metadata entry ({@code fileName} by default) whose {@code get} of an absent object
 * fails, and synchronous delivery to topic subscribers. For unit tests and for running without a sidecar; nothing is
 * persisted.
 */
public final class InMemoryDaprClient implements DaprClient {

    private final String bindingKeyMetadata;
    private final Map<String, Map<String, StateEntry>> stores = new ConcurrentHashMap<>();
    private final Map<String, Map<String, byte[]>> bindings = new ConcurrentHashMap<>();
    private final List<Message> published = new CopyOnWriteArrayList<>();
    private final Map<String, List<Consumer<Message>>> subscribers = new ConcurrentHashMap<>();
    private volatile boolean healthy = true;

    /** A message published through {@link #publish}. */
    public record Message(String pubsub, String topic, byte[] body, String contentType, Map<String, String> metadata) {

        public String bodyAsString() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    public InMemoryDaprClient() {
        this("fileName");
    }

    /** @param bindingKeyMetadata the binding metadata entry that names an object ({@code key} for S3, ...) */
    public InMemoryDaprClient(String bindingKeyMetadata) {
        this.bindingKeyMetadata = bindingKeyMetadata;
    }

    @Override
    public Optional<StateEntry> getState(String store, String key) {
        return Optional.ofNullable(store(store).get(key));
    }

    @Override
    public void saveState(String store, String key, String valueJson) {
        Map<String, StateEntry> entries = store(store);
        synchronized (entries) {
            entries.put(key, new StateEntry(key, valueJson, newEtag()));
        }
    }

    @Override
    public void insertState(String store, String key, String valueJson) {
        Map<String, StateEntry> entries = store(store);
        synchronized (entries) {
            if (entries.containsKey(key)) {
                throw new DaprEtagMismatchException("possible etag mismatch: " + key + " exists", "ERR_STATE_SAVE");
            }
            entries.put(key, new StateEntry(key, valueJson, newEtag()));
        }
    }

    @Override
    public void saveState(String store, String key, String valueJson, String etag) {
        Objects.requireNonNull(etag, "etag");
        Map<String, StateEntry> entries = store(store);
        synchronized (entries) {
            if (!etagMatches(entries.get(key), etag)) {
                throw new DaprEtagMismatchException("possible etag mismatch saving " + key, "ERR_STATE_SAVE");
            }
            entries.put(key, new StateEntry(key, valueJson, newEtag()));
        }
    }

    @Override
    public List<StateEntry> getBulkState(String store, List<String> keys) {
        Map<String, StateEntry> entries = store(store);
        List<StateEntry> found = new ArrayList<>();
        synchronized (entries) {
            for (String key : keys) {
                StateEntry entry = entries.get(key);
                if (entry != null) {
                    found.add(entry);
                }
            }
        }
        return found;
    }

    @Override
    public void transact(String store, List<StateOperation> operations) {
        Map<String, StateEntry> entries = store(store);
        synchronized (entries) {
            for (StateOperation op : operations) {
                StateEntry current = entries.get(op.key());
                boolean ok = switch (op.kind()) {
                    case INSERT -> current == null;
                    case UPSERT, DELETE -> op.etag() == null || etagMatches(current, op.etag());
                };
                if (!ok) {
                    throw new DaprEtagMismatchException("error while executing state transaction: possible etag "
                            + "mismatch on " + op.key(), TRANSACTION_ERROR);
                }
            }
            for (StateOperation op : operations) {
                if (op.kind() == StateOperation.Kind.DELETE) {
                    entries.remove(op.key());
                } else {
                    entries.put(op.key(), new StateEntry(op.key(), op.valueJson(), newEtag()));
                }
            }
        }
    }

    @Override
    public void deleteState(String store, String key, String etag) {
        Map<String, StateEntry> entries = store(store);
        synchronized (entries) {
            StateEntry current = entries.get(key);
            if (etag != null && current != null && !current.etag().equals(etag)) {
                throw new DaprEtagMismatchException("possible etag mismatch deleting " + key, "ERR_STATE_DELETE");
            }
            entries.remove(key);
        }
    }

    private static boolean etagMatches(StateEntry current, String etag) {
        return current != null && current.etag().equals(etag);
    }

    @Override
    public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
        Map<String, byte[]> objects = bindings.computeIfAbsent(binding, b -> new ConcurrentHashMap<>());
        String name = metadata.get(bindingKeyMetadata);
        switch (operation) {
            case "create" -> {
                objects.put(requireName(binding, name), data == null ? new byte[0] : data.clone());
                return new byte[0];
            }
            case "get" -> {
                byte[] object = objects.get(requireName(binding, name));
                if (object == null) {
                    throw new DaprException("error invoking output binding " + binding + ": file not found: " + name,
                            500, "ERR_INVOKE_OUTPUT_BINDING");
                }
                return object.clone();
            }
            case "delete" -> {
                if (objects.remove(requireName(binding, name)) == null) {
                    throw new DaprException("error invoking output binding " + binding + ": no such file: " + name,
                            500, "ERR_INVOKE_OUTPUT_BINDING");
                }
                return new byte[0];
            }
            default -> throw new DaprException("binding " + binding + " does not support operation " + operation,
                    400, "ERR_INVOKE_OUTPUT_BINDING");
        }
    }

    @Override
    public void publish(String pubsub, String topic, byte[] body, String contentType, Map<String, String> metadata) {
        Message message = new Message(pubsub, topic, body.clone(), contentType, Map.copyOf(metadata));
        published.add(message);
        for (Consumer<Message> subscriber : subscribers.getOrDefault(pubsub + "/" + topic, List.of())) {
            subscriber.accept(message);
        }
    }

    @Override
    public boolean isHealthy() {
        return healthy;
    }

    /** Subscribes {@code subscriber} to {@code topic} of {@code pubsub}; delivery is synchronous. */
    public void subscribe(String pubsub, String topic, Consumer<Message> subscriber) {
        subscribers.computeIfAbsent(pubsub + "/" + topic, t -> new CopyOnWriteArrayList<>()).add(subscriber);
    }

    /** Every message published so far, in order. */
    public List<Message> published() {
        return new ArrayList<>(published);
    }

    /** The object names currently stored in {@code binding}. */
    public List<String> bindingObjects(String binding) {
        return new ArrayList<>(bindings.getOrDefault(binding, Map.of()).keySet());
    }

    /** The keys currently stored in {@code store}. */
    public List<String> stateKeys(String store) {
        return new ArrayList<>(stores.getOrDefault(store, Map.of()).keySet());
    }

    public void setHealthy(boolean healthy) {
        this.healthy = healthy;
    }

    private Map<String, StateEntry> store(String store) {
        return stores.computeIfAbsent(store, s -> new ConcurrentHashMap<>());
    }

    private String requireName(String binding, String name) {
        if (name == null || name.isEmpty()) {
            throw new DaprException("binding " + binding + " needs metadata " + bindingKeyMetadata, 400,
                    "ERR_INVOKE_OUTPUT_BINDING");
        }
        return name;
    }

    private static String newEtag() {
        return UUID.randomUUID().toString();
    }
}
