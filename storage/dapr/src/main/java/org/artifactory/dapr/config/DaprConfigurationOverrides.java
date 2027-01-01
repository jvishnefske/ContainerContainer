package org.artifactory.dapr.config;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Overrides for {@code ConstantValues} / {@code artifactory.system.properties} from a Dapr configuration store (S11
 * of docs/dapr-migration.md). Every item whose key starts with {@code artifactory.} is a system property and wins
 * over the properties file; removing the item brings the file value back.
 * <p>
 * Changes are found by polling: Dapr's HTTP subscription calls the application back on an app port, which the
 * embedded Tomcat does not expose to the sidecar, while a poll needs nothing but the sidecar. Each poll that finds a
 * different item set calls the {@link Listener} once with the full new set; a failed poll keeps the last values and
 * is retried at the next interval. Constants read per call pick the change up at once; constants cached at startup
 * need a restart, as with the properties file.
 */
public final class DaprConfigurationOverrides implements AutoCloseable {

    /** The prefix of every Artifactory system property; other items of the store are not ours and are ignored. */
    public static final String PROPERTY_PREFIX = "artifactory.";

    private static final Logger log = LoggerFactory.getLogger(DaprConfigurationOverrides.class);

    private final DaprClient client;
    private final String store;
    private final Listener listener;
    private volatile Map<String, String> current = Map.of();
    private ScheduledExecutorService poller;

    /** Told about a new item set. */
    @FunctionalInterface
    public interface Listener {
        void changed(Map<String, String> overrides);
    }

    public DaprConfigurationOverrides(DaprClient client, String store, Listener listener) {
        this.client = Objects.requireNonNull(client, "client");
        this.store = Objects.requireNonNull(store, "store");
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    /**
     * Reads the store once, without telling the listener: the startup read, whose failure fails startup.
     *
     * @return the overrides
     * @throws DaprException when the store cannot be read
     */
    public Map<String, String> load() {
        try {
            current = read();
        } catch (DaprException e) {
            throw new DaprException("Cannot read Dapr configuration store '" + store + "': " + e.getMessage(), e);
        }
        log.info("Dapr configuration store '{}': {} system property override(s) {}", store, current.size(),
                current.keySet());
        return current;
    }

    /** The overrides of the last successful read. */
    public Map<String, String> current() {
        return current;
    }

    /**
     * Reads the store again and tells the listener when the overrides changed.
     *
     * @return true when they changed
     */
    public boolean poll() {
        Map<String, String> next;
        try {
            next = read();
        } catch (RuntimeException e) {
            log.warn("Dapr configuration store '{}' not readable, keeping the last overrides: {}", store,
                    e.getMessage());
            return false;
        }
        if (next.equals(current)) {
            return false;
        }
        log.info("Dapr configuration store '{}' changed: overrides now {}", store, next.keySet());
        current = next;
        listener.changed(next);
        return true;
    }

    /** Polls every {@code interval} on a daemon thread; a zero interval does nothing. */
    public synchronized void start(Duration interval) {
        if (interval.isZero() || poller != null) {
            return;
        }
        poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "dapr-configuration-" + store);
            thread.setDaemon(true);
            return thread;
        });
        long millis = interval.toMillis();
        poller.scheduleWithFixedDelay(this::poll, millis, millis, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void close() {
        if (poller != null) {
            poller.shutdownNow();
            poller = null;
        }
    }

    private Map<String, String> read() {
        Map<String, String> items = new TreeMap<>();
        client.getConfiguration(store, List.of()).forEach((key, value) -> {
            if (key.startsWith(PROPERTY_PREFIX)) {
                items.put(key, value);
            }
        });
        return Collections.unmodifiableMap(items);
    }
}
