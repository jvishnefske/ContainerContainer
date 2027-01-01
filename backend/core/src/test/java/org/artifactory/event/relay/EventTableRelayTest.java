package org.artifactory.event.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.dapr.relay.OutboxRelay;
import org.artifactory.event.EventType;
import org.artifactory.repo.event.EventInfo;
import org.artifactory.storage.StorageException;
import org.artifactory.storage.db.event.dao.StorageEventsDao;
import org.artifactory.storage.event.EventsService;
import org.artifactory.storage.event.StorageEventInfo;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * D6: committed rows of node_events and storage_events reach Dapr pub/sub as CloudEvents through the relay, read
 * through the same services the tables' own consumers use, with the tables left as they are.
 */
class EventTableRelayTest {

    private static final long NOW = 10_000_000L;
    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryDaprClient dapr = new InMemoryDaprClient();
    private final DaprEventPublisher publisher = new DaprEventPublisher(dapr, "pubsub", mapper);
    private final Clock clock = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);

    private OutboxRelay relay(String name, org.artifactory.dapr.relay.OutboxSource source, Duration settle,
            OutboxRelay.StartFrom startFrom) {
        return new OutboxRelay(name, source, publisher, dapr, "statestore", 100, settle, startFrom, clock);
    }

    @Test
    void nodeEventsBecomeCloudEventsKeyedByRepository() throws Exception {
        EventsService events = mock(EventsService.class);
        when(events.getEventsAfter(eq(0L), isNull(), isNull(), eq(100), eq(""))).thenReturn(List.of(
                new EventInfo(41, NOW - 5, EventType.create, "libs-release/org/a.jar", Set.of("b", "a")),
                new EventInfo(42, NOW - 4, EventType.delete, "libs-release", null)));
        when(events.getEventsAfter(eq(42L), isNull(), isNull(), eq(100), eq(""))).thenReturn(List.of());

        int published = relay("node_events", new NodeEventsOutboxSource(events, "artifactory//node-1"), Duration.ZERO,
                OutboxRelay.StartFrom.EARLIEST).relayOnce();

        assertThat(published).isEqualTo(2);
        List<InMemoryDaprClient.Message> messages = dapr.published();
        assertThat(messages).extracting(InMemoryDaprClient.Message::topic)
                .containsOnly(NodeEventsOutboxSource.TOPIC);
        assertThat(messages.getFirst().metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "libs-release"));
        JsonNode first = mapper.readTree(messages.getFirst().body());
        assertThat(first.get("id").asText()).isEqualTo("node_events-41");
        assertThat(first.get("source").asText()).isEqualTo("artifactory//node-1");
        assertThat(first.get("type").asText()).isEqualTo("artifactory.node.create");
        assertThat(first.get("subject").asText()).isEqualTo("libs-release/org/a.jar");
        assertThat(first.get("sequence").asText()).isEqualTo("41");
        JsonNode data = first.get("data");
        assertThat(data.get("eventId").asLong()).isEqualTo(41);
        assertThat(data.get("timestamp").asLong()).isEqualTo(NOW - 5);
        assertThat(data.get("repoKey").asText()).isEqualTo("libs-release");
        assertThat(data.get("hints").toString()).isEqualTo("[\"a\",\"b\"]");
        JsonNode second = mapper.readTree(messages.get(1).body());
        assertThat(second.get("type").asText()).isEqualTo("artifactory.node.delete");
        assertThat(second.get("data").get("hints").size()).isZero();
        assertThat(messages.get(1).metadata()).containsEntry("partitionKey", "libs-release");
        assertThat(dapr.getState("statestore", "outbox-relay-node_events").orElseThrow().valueJson())
                .isEqualTo("{\"eventId\":42}");
    }

    @Test
    void aNewNodeEventRelayStartsAfterTheNewestLoggedEvent() {
        EventsService events = mock(EventsService.class);
        when(events.getLastEventLogId()).thenReturn(900L);
        when(events.getEventsAfter(anyLong(), isNull(), isNull(), anyInt(), eq(""))).thenReturn(List.of());

        relay("node_events", new NodeEventsOutboxSource(events, "a"), Duration.ZERO, OutboxRelay.StartFrom.LATEST)
                .relayOnce();

        assertThat(dapr.getState("statestore", "outbox-relay-node_events").orElseThrow().valueJson())
                .isEqualTo("{\"eventId\":900}");
    }

    @Test
    void storageEventsBecomeCloudEventsKeyedBySha1AfterTheSettleTime() throws Exception {
        StorageEventsDao dao = mock(StorageEventsDao.class);
        when(dao.loadEventsByParams(0L, 100L)).thenReturn(List.of(
                new StorageEventInfo(7, NOW - 60_000, EventType.delete, "aaa", "bbb", 12,
                        new StorageEventInfo.Data(2)),
                new StorageEventInfo(8, NOW - 1_000, EventType.delete, "ccc", "ddd", 3, null)));
        StorageEventsOutboxSource source = new StorageEventsOutboxSource(dao, "artifactory//node-1");

        int published = relay("storage_events", source, Duration.ofSeconds(5), OutboxRelay.StartFrom.LATEST)
                .relayOnce();

        assertThat(published).as("the row younger than the settle time waits").isEqualTo(1);
        assertThat(source.latestId()).isZero();
        InMemoryDaprClient.Message message = dapr.published().getFirst();
        assertThat(message.topic()).isEqualTo(StorageEventsOutboxSource.TOPIC);
        assertThat(message.metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "aaa"));
        JsonNode event = mapper.readTree(message.body());
        assertThat(event.get("id").asText()).isEqualTo("storage_events-7");
        assertThat(event.get("type").asText()).isEqualTo("artifactory.storage.delete");
        assertThat(event.get("subject").asText()).isEqualTo("sha1/aaa");
        assertThat(event.get("sequence").asText()).isEqualTo("7");
        JsonNode data = event.get("data");
        assertThat(data.get("sha256").asText()).isEqualTo("bbb");
        assertThat(data.get("size").asLong()).isEqualTo(12);
        assertThat(data.get("retryCount").asInt()).isEqualTo(2);
        assertThat(dapr.getState("statestore", "outbox-relay-storage_events").orElseThrow().valueJson())
                .isEqualTo("{\"eventId\":7}");
    }

    @Test
    void aStorageEventReadFailureIsAStorageException() throws Exception {
        StorageEventsDao dao = mock(StorageEventsDao.class);
        when(dao.loadEventsByParams(anyLong(), anyLong())).thenThrow(new SQLException("db down"));

        assertThatThrownBy(() -> new StorageEventsOutboxSource(dao, "a").after(3, 10))
                .isInstanceOf(StorageException.class).hasMessageContaining("after 3");
    }

    @Test
    void theRelaysStartWithTheContextAndStopWithIt() {
        EventsService events = mock(EventsService.class);
        OutboxRelay relay = relay("node_events", new NodeEventsOutboxSource(events, "a"), Duration.ZERO,
                OutboxRelay.StartFrom.EARLIEST);
        DaprEventRelays relays = new DaprEventRelays(List.of(relay), Duration.ofHours(1));

        relays.onContextCreated();
        relays.stop();

        assertThat(relays.getRelays()).containsExactly(relay);
    }
}
