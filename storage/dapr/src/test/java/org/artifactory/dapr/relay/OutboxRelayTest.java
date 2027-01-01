package org.artifactory.dapr.relay;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.DaprJob;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.StateEntry;
import org.artifactory.dapr.pubsub.CloudEvent;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D6: committed outbox rows reach pub/sub in id order, at least once, with the cursor in a Dapr state store. */
class OutboxRelayTest {

    private static final long NOW = 1_000_000L;
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    private final ObjectMapper mapper = new ObjectMapper();
    private final FailingDapr dapr = new FailingDapr();
    private final TableSource table = new TableSource();

    private OutboxRelay relay(int batchSize, Duration settle, OutboxRelay.StartFrom startFrom) {
        return new OutboxRelay("node_events", table, new DaprEventPublisher(dapr, "pubsub", mapper), dapr,
                "statestore", batchSize, settle, startFrom, CLOCK);
    }

    private List<String> publishedIds() {
        return dapr.memory.published().stream().map(m -> {
            try {
                return mapper.readTree(m.body()).get("id").asText();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    private String cursor() {
        return dapr.memory.getState("statestore", "outbox-relay-node_events").map(StateEntry::valueJson)
                .orElse(null);
    }

    @Test
    void publishesEveryRowInIdOrderAcrossBatchesAndSavesTheCursor() {
        for (int i = 1; i <= 7; i++) {
            table.add(i * 10L, NOW - 60_000);
        }
        OutboxRelay relay = relay(3, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST);

        assertThat(relay.relayOnce()).isEqualTo(7);

        assertThat(publishedIds()).containsExactly("e-10", "e-20", "e-30", "e-40", "e-50", "e-60", "e-70");
        assertThat(cursor()).isEqualTo("{\"eventId\":70}");
        InMemoryDaprClient.Message first = dapr.memory.published().getFirst();
        assertThat(first.topic()).isEqualTo("artifactory.node_events");
        assertThat(first.metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "repo-10"));
        assertThat(relay.relayOnce()).isZero();
        assertThat(dapr.memory.published()).hasSize(7);
    }

    @Test
    void aNewRelayResumesFromTheSavedCursor() {
        table.add(1, NOW - 1);
        table.add(2, NOW - 1);
        relay(10, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST).relayOnce();
        table.add(3, NOW - 1);

        assertThat(relay(10, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST).relayOnce()).isEqualTo(1);

        assertThat(publishedIds()).containsExactly("e-1", "e-2", "e-3");
    }

    @Test
    void startingFromLatestSkipsTheBacklogAndSavesTheStartingCursor() {
        table.add(1, NOW - 1);
        table.add(2, NOW - 1);
        OutboxRelay relay = relay(10, Duration.ZERO, OutboxRelay.StartFrom.LATEST);

        assertThat(relay.relayOnce()).isZero();
        assertThat(cursor()).isEqualTo("{\"eventId\":2}");
        table.add(3, NOW - 1);

        assertThat(relay.relayOnce()).isEqualTo(1);
        assertThat(publishedIds()).containsExactly("e-3");
    }

    @Test
    void aRowYoungerThanTheSettleTimeWaitsAndHoldsBackTheRowsAfterIt() {
        table.add(1, NOW - 10_000);
        table.add(2, NOW - 1_000);
        table.add(3, NOW - 10_000);
        OutboxRelay relay = relay(10, Duration.ofSeconds(5), OutboxRelay.StartFrom.EARLIEST);

        assertThat(relay.relayOnce()).isEqualTo(1);

        assertThat(publishedIds()).containsExactly("e-1");
        assertThat(cursor()).isEqualTo("{\"eventId\":1}");
    }

    @Test
    void aPublishFailureKeepsWhatWasPublishedAndTheNextPassRetriesTheFailedRow() {
        table.add(1, NOW - 1);
        table.add(2, NOW - 1);
        table.add(3, NOW - 1);
        OutboxRelay relay = relay(10, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST);
        dapr.failPublishAfter.set(1);

        assertThatThrownBy(relay::relayOnce).isInstanceOf(DaprException.class);
        assertThat(cursor()).isEqualTo("{\"eventId\":1}");

        dapr.failPublishAfter.set(-1);
        assertThat(relay.relayOnce()).isEqualTo(2);
        assertThat(publishedIds()).containsExactly("e-1", "e-2", "e-3");
    }

    @Test
    void aCursorSaveFailureRepublishesOnTheNextPassAtLeastOnce() {
        table.add(1, NOW - 1);
        OutboxRelay relay = relay(10, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST);
        relay.relayOnce();
        table.add(2, NOW - 1);
        dapr.failSave = true;

        assertThatThrownBy(relay::relayOnce).isInstanceOf(DaprException.class);

        dapr.failSave = false;
        assertThat(relay.relayOnce()).isEqualTo(1);
        assertThat(publishedIds()).containsExactly("e-1", "e-2", "e-2");
    }

    @Test
    void aCorruptCursorIsRefused() {
        table.add(1, NOW - 1);
        dapr.memory.saveState("statestore", "outbox-relay-node_events", "{\"other\":1}");
        assertThatThrownBy(relay(10, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST)::relayOnce)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("no eventId");

        dapr.memory.saveState("statestore", "outbox-relay-node_events", "\"unterminated");
        assertThatThrownBy(relay(10, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST)::relayOnce)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("not JSON");
        assertThat(dapr.memory.published()).isEmpty();
    }

    @Test
    void theScheduledRelayPublishesNewRowsAndSurvivesFailures() throws InterruptedException {
        OutboxRelay relay = new OutboxRelay("node_events", table, new DaprEventPublisher(dapr, "pubsub", mapper),
                dapr, "statestore", 10, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST, Clock.systemUTC());
        dapr.failPublishAfter.set(0);
        table.add(1, 0);
        try {
            relay.start(Duration.ofMillis(20));
            relay.start(Duration.ofMillis(20));
            eventually(() -> dapr.publishAttempts.get() >= 2);
            dapr.failPublishAfter.set(-1);
            eventually(() -> publishedIds().contains("e-1"));
            table.add(2, 0);
            eventually(() -> publishedIds().contains("e-2"));
        } finally {
            relay.close();
        }
        assertThatCode(relay::close).doesNotThrowAnyException();
        assertThat(relay.getName()).isEqualTo("node_events");
    }

    @Test
    void theConstructorRefusesBadArguments() {
        DaprEventPublisher publisher = new DaprEventPublisher(dapr, "pubsub", mapper);
        assertThatThrownBy(() -> new OutboxRelay("Bad Name", table, publisher, dapr, "statestore", 1,
                Duration.ZERO, OutboxRelay.StartFrom.EARLIEST, CLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OutboxRelay(null, table, publisher, dapr, "statestore", 1,
                Duration.ZERO, OutboxRelay.StartFrom.EARLIEST, CLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OutboxRelay("ok", table, publisher, dapr, "statestore", 0,
                Duration.ZERO, OutboxRelay.StartFrom.EARLIEST, CLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OutboxEvent(1, 1, null, event(1), null))
                .isInstanceOf(NullPointerException.class);
        OutboxRelay negativeSettle = new OutboxRelay("ok", table, publisher, dapr, "statestore", 1,
                Duration.ofSeconds(-1), OutboxRelay.StartFrom.EARLIEST, CLOCK);
        table.add(1, NOW);
        assertThat(negativeSettle.relayOnce()).isEqualTo(1);
        assertThat(negativeSettle.cursorKey()).isEqualTo("outbox-relay-ok");
    }

    private static void eventually(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition met within 10 s").isLessThan(deadline);
            Thread.sleep(10);
        }
    }

    private static CloudEvent event(long id) {
        return new CloudEvent("e-" + id, "artifactory//test", "artifactory.node.create", "repo-" + id + "/a",
                null, Map.of("eventId", id), Map.of());
    }

    /** An outbox table in memory. */
    private static final class TableSource implements OutboxSource {
        private final List<OutboxEvent> rows = new CopyOnWriteArrayList<>();

        void add(long id, long timestamp) {
            rows.add(new OutboxEvent(id, timestamp, "artifactory.node_events", event(id), "repo-" + id));
        }

        @Override
        public List<OutboxEvent> after(long cursor, int limit) {
            List<OutboxEvent> result = new ArrayList<>();
            for (OutboxEvent row : rows) {
                if (row.id() > cursor && result.size() < limit) {
                    result.add(row);
                }
            }
            return result;
        }

        @Override
        public long latestId() {
            return rows.stream().mapToLong(OutboxEvent::id).max().orElse(0);
        }
    }

    /** The in-memory sidecar with injectable publish and save failures. */
    private static final class FailingDapr implements DaprClient {
        final InMemoryDaprClient memory = new InMemoryDaprClient();
        final AtomicInteger failPublishAfter = new AtomicInteger(-1);
        final AtomicInteger publishAttempts = new AtomicInteger();
        volatile boolean failSave;

        @Override
        public Optional<StateEntry> getState(String store, String key) {
            return memory.getState(store, key);
        }

        @Override
        public void saveState(String store, String key, String valueJson) {
            if (failSave) {
                throw new DaprException("save refused", 500, "ERR_STATE_SAVE");
            }
            memory.saveState(store, key, valueJson);
        }

        @Override
        public void insertState(String store, String key, String valueJson) {
            memory.insertState(store, key, valueJson);
        }

        @Override
        public void deleteState(String store, String key, String etag) {
            memory.deleteState(store, key, etag);
        }

        @Override
        public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
            return memory.invokeBinding(binding, operation, data, metadata);
        }

        @Override
        public void publish(String pubsub, String topic, byte[] body, String contentType,
                Map<String, String> metadata) {
            publishAttempts.incrementAndGet();
            int after = failPublishAfter.get();
            if (after >= 0 && memory.published().size() >= after) {
                throw new DaprException("publish refused", 500, "ERR_PUBSUB_PUBLISH_MESSAGE");
            }
            memory.publish(pubsub, topic, body, contentType, metadata);
        }

        @Override
        public void saveState(String store, String key, String valueJson, String etag, Duration ttl) {
            memory.saveState(store, key, valueJson, etag, ttl);
        }

        @Override
        public void scheduleJob(String name, DaprJob job, boolean overwrite) {
            memory.scheduleJob(name, job, overwrite);
        }

        @Override
        public Optional<DaprJob> getJob(String name) {
            return memory.getJob(name);
        }

        @Override
        public void deleteJob(String name) {
            memory.deleteJob(name);
        }

        @Override
        public boolean isHealthy() {
            return memory.isHealthy();
        }
    }
}
