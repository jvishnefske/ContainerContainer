package org.artifactory.dapr.relay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.StateEntry;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Relays the committed rows of one outbox table to a Dapr pub/sub component (the transactional outbox pattern). The
 * table is written in the same database transaction as the change it records and stays the source of truth; the
 * relay reads what is committed, publishes it, and then advances a cursor kept in a Dapr state store under
 * {@code outbox-relay-<name>}.
 * <p>
 * Guarantees: events are published in id order, after their transaction committed, at least once. The cursor moves
 * only after a batch was published, so a crash or a publish failure republishes from the last saved cursor;
 * subscribers dedupe on the CloudEvent id, which is stable per row. A publish failure stops the pass at the failed
 * event (no later event overtakes it) and the next pass retries it.
 * <p>
 * A row younger than the settle time waits for the next pass: with ids drawn from a sequence, a transaction that
 * commits late can insert a smaller id than one already visible, and the settle time gives it the chance to commit
 * before the cursor passes its id. One relay per table: the cursor is last-write-wins.
 */
public final class OutboxRelay implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,64}");

    /** Where a relay with no saved cursor starts. */
    public enum StartFrom {
        /** every row still in the table */
        EARLIEST,
        /** only rows written after the relay first started */
        LATEST
    }

    private final String name;
    private final OutboxSource source;
    private final DaprEventPublisher publisher;
    private final DaprClient dapr;
    private final String stateStore;
    private final int batchSize;
    private final Duration settle;
    private final StartFrom startFrom;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();
    private ScheduledExecutorService executor;
    private Long cursor;

    /**
     * @param name       the relay's name, also its cursor key ({@code outbox-relay-<name>}); lowercase letters,
     *                   digits, {@code _} and {@code -}
     * @param source     the outbox table
     * @param publisher  publishes to the pub/sub component
     * @param dapr       the sidecar client holding the cursor
     * @param stateStore the state store component for the cursor
     * @param batchSize  rows read per query
     * @param settle     minimum age of a row before it is published
     * @param startFrom  where to start without a saved cursor
     * @param clock      the clock for the settle time
     */
    public OutboxRelay(String name, OutboxSource source, DaprEventPublisher publisher, DaprClient dapr,
            String stateStore, int batchSize, Duration settle, StartFrom startFrom, Clock clock) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("'" + name + "' is not a relay name");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be positive: " + batchSize);
        }
        this.name = name;
        this.source = Objects.requireNonNull(source, "source");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.dapr = Objects.requireNonNull(dapr, "dapr");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.batchSize = batchSize;
        this.settle = settle.isNegative() ? Duration.ZERO : settle;
        this.startFrom = Objects.requireNonNull(startFrom, "startFrom");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public String getName() {
        return name;
    }

    /** The state store key of this relay's cursor. */
    public String cursorKey() {
        return "outbox-relay-" + name;
    }

    /**
     * Publishes every settled row after the cursor, batch by batch, saving the cursor after each batch.
     *
     * @return the number of events published
     * @throws org.artifactory.dapr.DaprException when the cursor cannot be read or saved, or a publish fails (the
     *                                            events published before it are kept by the saved cursor)
     */
    public synchronized int relayOnce() {
        long position = loadCursor();
        int published = 0;
        long settledBefore = clock.millis() - settle.toMillis();
        while (true) {
            List<OutboxEvent> batch = source.after(position, batchSize);
            long before = position;
            boolean settledBatch = true;
            try {
                for (OutboxEvent event : batch) {
                    if (event.timestamp() > settledBefore) {
                        settledBatch = false;
                        break;
                    }
                    publisher.publish(event.topic(), event.event(), event.partitionKey());
                    position = event.id();
                    published++;
                }
            } finally {
                if (position != before) {
                    saveCursor(position);
                }
            }
            if (!settledBatch || batch.size() < batchSize) {
                return published;
            }
        }
    }

    /**
     * Runs {@link #relayOnce} every {@code interval} on a daemon thread until {@link #close}. Failures are logged and
     * retried on the next run.
     */
    public synchronized void start(Duration interval) {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "outbox-relay-" + name);
            thread.setDaemon(true);
            return thread;
        });
        long millis = Math.max(1, interval.toMillis());
        executor.scheduleWithFixedDelay(this::relayLogged, 0, millis, TimeUnit.MILLISECONDS);
        log.info("Outbox relay {} started: every {} ms to pubsub {}", name, millis, publisher.getPubsub());
    }

    /** One {@link #relayOnce} that logs instead of throwing. */
    void relayLogged() {
        try {
            int published = relayOnce();
            if (published > 0) {
                log.debug("Outbox relay {} published {} events", name, published);
            }
        } catch (RuntimeException e) {
            log.warn("Outbox relay {} failed, retrying on its next run: {}", name, e.getMessage());
            log.debug("Outbox relay {} failure", name, e);
        }
    }

    @Override
    public void close() {
        ScheduledExecutorService running;
        synchronized (this) {
            running = executor;
            executor = null;
        }
        if (running == null) {
            return;
        }
        running.shutdown();
        try {
            if (!running.awaitTermination(10, TimeUnit.SECONDS)) {
                running.shutdownNow();
            }
        } catch (InterruptedException e) {
            running.shutdownNow();
            Thread.currentThread().interrupt();
        }
        log.info("Outbox relay {} stopped", name);
    }

    private long loadCursor() {
        if (cursor != null) {
            return cursor;
        }
        Optional<StateEntry> saved = dapr.getState(stateStore, cursorKey());
        if (saved.isPresent()) {
            cursor = parseCursor(saved.get().valueJson());
        } else {
            long start = startFrom == StartFrom.LATEST ? source.latestId() : 0L;
            saveCursor(start);
            log.info("Outbox relay {} has no cursor: starting after event {} ({})", name, start, startFrom);
        }
        return cursor;
    }

    private long parseCursor(String json) {
        try {
            JsonNode eventId = mapper.readTree(json).get("eventId");
            if (eventId == null || !eventId.canConvertToLong()) {
                throw new IllegalStateException("cursor " + cursorKey() + " has no eventId: " + json);
            }
            return eventId.asLong();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cursor " + cursorKey() + " is not JSON: " + json, e);
        }
    }

    private void saveCursor(long eventId) {
        dapr.saveState(stateStore, cursorKey(), "{\"eventId\":" + eventId + "}");
        cursor = eventId;
    }
}
