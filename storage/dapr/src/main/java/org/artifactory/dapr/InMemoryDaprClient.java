package org.artifactory.dapr;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-process {@link DaprClient} with the semantics daprd 1.19 showed in spike 001 for state.sqlite,
 * bindings.localstorage and pubsub.in-memory: etag per state version, insert-only first-write, etag-checked deletes,
 * compare-and-set saves and expiry (ttl), binding objects keyed by one metadata entry ({@code fileName} by default)
 * whose {@code get} of an absent object fails, synchronous delivery to topic subscribers, and a job table with the
 * scheduler's name rules (no trigger delivery: tests call the application channel themselves). For unit tests and
 * for running without a sidecar; nothing is persisted.
 */
public final class InMemoryDaprClient implements DaprClient {

    private final String bindingKeyMetadata;
    private final Map<String, Map<String, StateEntry>> stores = new ConcurrentHashMap<>();
    private final Map<String, Instant> expiries = new ConcurrentHashMap<>();
    private final Map<String, Map<String, byte[]>> bindings = new ConcurrentHashMap<>();
    private final List<Message> published = new CopyOnWriteArrayList<>();
    private final Map<String, List<Consumer<Message>>> subscribers = new ConcurrentHashMap<>();
    private final Map<String, DaprJob> jobs = new ConcurrentHashMap<>();
    private volatile boolean healthy = true;
    private volatile Clock clock = Clock.systemUTC();
    private volatile boolean insertConflictAsError;
    private final ObjectMapper mapper = new ObjectMapper();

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
    public synchronized Optional<StateEntry> getState(String store, String key) {
        expire(store, key);
        return Optional.ofNullable(store(store).get(key));
    }

    @Override
    public void saveState(String store, String key, String valueJson) {
        saveState(store, key, valueJson, null, null);
    }

    @Override
    public synchronized void insertState(String store, String key, String valueJson) {
        expire(store, key);
        StateEntry previous = store(store).putIfAbsent(key, new StateEntry(key, valueJson, newEtag()));
        if (previous != null && insertConflictAsError) {
            throw new DaprException("failed saving state in state store " + store + ": no item was updated", 500,
                    "ERR_STATE_SAVE");
        }
        if (previous != null) {
            throw new DaprEtagMismatchException("possible etag mismatch: " + key + " exists", "ERR_STATE_SAVE");
        }
    }

    @Override
    public synchronized void saveState(String store, String key, String valueJson, String etag, Duration ttl) {
        expire(store, key);
        Map<String, StateEntry> entries = store(store);
        if (etag != null) {
            StateEntry current = entries.get(key);
            if (current == null || !current.etag().equals(etag)) {
                throw new DaprEtagMismatchException("possible etag mismatch saving " + key, "ERR_STATE_SAVE");
            }
        }
        entries.put(key, new StateEntry(key, valueJson, newEtag()));
        if (ttl == null) {
            expiries.remove(store + "/" + key);
        } else {
            expiries.put(store + "/" + key, clock.instant().plusSeconds(HttpDaprClient.ttlSeconds(ttl)));
        }
    }

    @Override
    public synchronized void deleteState(String store, String key, String etag) {
        expire(store, key);
        Map<String, StateEntry> entries = store(store);
        StateEntry current = entries.get(key);
        if (etag != null && current != null && !current.etag().equals(etag)) {
            throw new DaprEtagMismatchException("possible etag mismatch deleting " + key, "ERR_STATE_DELETE");
        }
        entries.remove(key);
        expiries.remove(store + "/" + key);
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
                if (objects.remove(requireName(binding, name)) == null && isLocalStorage()) {
                    throw new DaprException("error invoking output binding " + binding + ": no such file: " + name,
                            500, "ERR_INVOKE_OUTPUT_BINDING");
                }
                return new byte[0];
            }
            default -> throw new DaprException("binding " + binding + " does not support operation " + operation,
                    400, "ERR_INVOKE_OUTPUT_BINDING");
        }
    }

    /**
     * Only {@code list}, answered the way daprd 1.19.3 does: bindings.localstorage ({@code fileName} objects) ignores
     * the request and returns every object as an absolute path under its root ({@code /in-memory/<binding>/});
     * object stores ({@code key} objects, bindings.aws.s3) take {@code prefix}, {@code maxResults} (1000) and
     * {@code marker} and answer a ListObjects document ({@code Contents[].Key}, {@code Size}, {@code IsTruncated};
     * {@code NextMarker} stays null, as AWS leaves it without a delimiter).
     */
    @Override
    public byte[] invokeBindingJson(String binding, String operation, String dataJson, Map<String, String> metadata) {
        if (!"list".equals(operation)) {
            throw new DaprException("binding " + binding + " does not support JSON operation " + operation, 400,
                    "ERR_INVOKE_OUTPUT_BINDING");
        }
        Map<String, byte[]> objects = bindings.getOrDefault(binding, Map.of());
        List<String> names = new ArrayList<>(new TreeMap<>(objects).keySet());
        if (isLocalStorage()) {
            return json(names.stream().map(n -> "/in-memory/" + binding + "/" + n).toList());
        }
        JsonNode request = readJson(dataJson == null ? "{}" : dataJson);
        String prefix = request.path("prefix").asText("");
        String marker = request.path("marker").asText("");
        int max = request.path("maxResults").asInt(1000);
        List<String> matching = names.stream().filter(n -> n.startsWith(prefix) && n.compareTo(marker) > 0).toList();
        List<Map<String, Object>> contents = new ArrayList<>();
        for (String name : matching.subList(0, Math.min(max, matching.size()))) {
            Map<String, Object> object = new LinkedHashMap<>();
            object.put("Key", name);
            object.put("Size", objects.get(name).length);
            contents.add(object);
        }
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("Contents", contents);
        page.put("IsTruncated", matching.size() > max);
        page.put("NextMarker", null);
        return json(page);
    }

    /**
     * Makes an insert-only write of an existing key fail the way state.postgresql (v2) does in daprd 1.19.3: HTTP 500
     * {@code ERR_STATE_SAVE} "no item was updated", not the 409 etag mismatch state.sqlite answers.
     */
    public void setInsertConflictAsError(boolean insertConflictAsError) {
        this.insertConflictAsError = insertConflictAsError;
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
    public void scheduleJob(String name, DaprJob job, boolean overwrite) {
        if (overwrite) {
            jobs.put(name, job);
        } else if (jobs.putIfAbsent(name, job) != null) {
            throw new DaprJobExistsException("failed to schedule job due to: rpc error: code = AlreadyExists desc = "
                    + "job already exists: " + name, "DAPR_SCHEDULER_SCHEDULE_JOB");
        }
    }

    @Override
    public Optional<DaprJob> getJob(String name) {
        return Optional.ofNullable(jobs.get(name));
    }

    @Override
    public void deleteJob(String name) {
        jobs.remove(name);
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

    /** The keys currently stored in {@code store} (expired entries excluded). */
    public synchronized List<String> stateKeys(String store) {
        for (String key : new ArrayList<>(store(store).keySet())) {
            expire(store, key);
        }
        return new ArrayList<>(store(store).keySet());
    }

    /** The jobs currently scheduled, by name. */
    public Map<String, DaprJob> jobs() {
        return Map.copyOf(jobs);
    }

    /** The clock that decides state expiry (ttl); the system clock by default. */
    public void setClock(Clock clock) {
        this.clock = clock;
    }

    public void setHealthy(boolean healthy) {
        this.healthy = healthy;
    }

    private Map<String, StateEntry> store(String store) {
        return stores.computeIfAbsent(store, s -> new ConcurrentHashMap<>());
    }

    private void expire(String store, String key) {
        Instant expiry = expiries.get(store + "/" + key);
        if (expiry != null && !clock.instant().isBefore(expiry)) {
            store(store).remove(key);
            expiries.remove(store + "/" + key);
        }
    }

    private String requireName(String binding, String name) {
        if (name == null || name.isEmpty()) {
            throw new DaprException("binding " + binding + " needs metadata " + bindingKeyMetadata, 400,
                    "ERR_INVOKE_OUTPUT_BINDING");
        }
        return name;
    }

    private boolean isLocalStorage() {
        return "fileName".equals(bindingKeyMetadata);
    }

    private byte[] json(Object value) {
        try {
            return mapper.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise " + value, e);
        }
    }

    private JsonNode readJson(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new DaprException("binding request data is not JSON: " + e.getOriginalMessage(), 400,
                    "ERR_MALFORMED_REQUEST");
        }
    }

    private static String newEtag() {
        return UUID.randomUUID().toString();
    }
}
