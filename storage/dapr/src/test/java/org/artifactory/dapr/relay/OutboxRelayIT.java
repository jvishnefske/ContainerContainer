package org.artifactory.dapr.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.artifactory.dapr.Daprd;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.pubsub.CloudEvent;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D6 against a real daprd (state.sqlite for the cursor, pubsub.in-memory): rows of an outbox table reach a
 * subscriber as CloudEvents in id order, and a second relay resumes after the cursor the first one saved.
 */
class OutboxRelayIT {

    private static final String TOPIC = "artifactory.node_events";
    private static final LinkedBlockingQueue<byte[]> RECEIVED = new LinkedBlockingQueue<>();
    private static HttpServer app;
    private static Daprd daprd;
    private static HttpDaprClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeAll
    static void start() throws Exception {
        app = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        app.createContext("/dapr/subscribe", exchange -> {
            byte[] body = ("[{\"pubsubname\":\"pubsub\",\"topic\":\"" + TOPIC + "\",\"route\":\"/events\"}]")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        app.createContext("/events", exchange -> {
            RECEIVED.add(exchange.getRequestBody().readAllBytes());
            byte[] ok = "{\"status\":\"SUCCESS\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(ok);
            }
        });
        app.start();
        daprd = Daprd.start(app.getAddress().getPort());
        client = new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(10));
    }

    @AfterAll
    static void stop() throws Exception {
        if (daprd != null) {
            daprd.close();
        }
        if (app != null) {
            app.stop(0);
        }
    }

    private OutboxRelay relay(List<OutboxEvent> table) {
        OutboxSource source = new OutboxSource() {
            @Override
            public List<OutboxEvent> after(long cursor, int limit) {
                return table.stream().filter(e -> e.id() > cursor).limit(limit).toList();
            }

            @Override
            public long latestId() {
                return table.isEmpty() ? 0 : table.getLast().id();
            }
        };
        return new OutboxRelay("it-node-events", source, new DaprEventPublisher(client, "pubsub", mapper), client,
                "statestore", 2, Duration.ZERO, OutboxRelay.StartFrom.EARLIEST, Clock.systemUTC());
    }

    private static OutboxEvent row(long id) {
        return new OutboxEvent(id, 0, TOPIC, new CloudEvent("node_events-" + id, "artifactory//it",
                "artifactory.node.create", "libs/a-" + id, null, Map.of("eventId", id), Map.of("sequence",
                Long.toString(id))), "libs");
    }

    private List<String> receivedIds(int count) throws Exception {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            byte[] delivered = RECEIVED.poll(15, TimeUnit.SECONDS);
            assertThat(delivered).as("event %d delivered", i).isNotNull();
            JsonNode event = mapper.readTree(delivered);
            assertThat(event.get("topic").asText()).isEqualTo(TOPIC);
            ids.add(event.get("id").asText());
        }
        return ids;
    }

    @Test
    void rowsReachTheSubscriberInOrderAndASecondRelayResumesAfterTheSavedCursor() throws Exception {
        List<OutboxEvent> table = new ArrayList<>(List.of(row(1), row(2), row(3)));

        assertThat(relay(table).relayOnce()).isEqualTo(3);
        assertThat(receivedIds(3)).containsExactly("node_events-1", "node_events-2", "node_events-3");
        assertThat(client.getState("statestore", "outbox-relay-it-node-events").orElseThrow().valueJson())
                .isEqualTo("{\"eventId\":3}");

        table.add(row(4));
        assertThat(relay(table).relayOnce()).isEqualTo(1);
        assertThat(receivedIds(1)).containsExactly("node_events-4");
        assertThat(RECEIVED.poll(1, TimeUnit.SECONDS)).as("nothing republished").isNull();
    }
}
