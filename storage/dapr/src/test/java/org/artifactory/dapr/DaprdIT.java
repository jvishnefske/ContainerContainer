package org.artifactory.dapr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.artifactory.dapr.pubsub.CloudEvent;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * D1, D3 against a real daprd (components/local: state.sqlite, bindings.localstorage, pubsub.in-memory): the HTTP
 * client's semantics match the fake's, and a published CloudEvent reaches a subscriber unchanged.
 */
class DaprdIT {

    private static final String TOPIC = "artifactory.mb_repository";
    private static final LinkedBlockingQueue<byte[]> RECEIVED = new LinkedBlockingQueue<>();
    private static HttpServer app;
    private static Daprd daprd;
    private static HttpDaprClient client;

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

    @Test
    void stateSemanticsMatchTheFake() {
        assertThat(client.getState("statestore", "it-k")).isEmpty();
        client.insertState("statestore", "it-k", "{\"v\":1}");
        assertThatThrownBy(() -> client.insertState("statestore", "it-k", "{\"v\":2}"))
                .isInstanceOf(DaprEtagMismatchException.class);
        StateEntry entry = client.getState("statestore", "it-k").orElseThrow();
        assertThat(entry.valueJson()).isEqualTo("{\"v\":1}");
        assertThat(entry.etag()).isNotBlank();

        client.saveState("statestore", "it-k", "{\"v\":3}");
        assertThatThrownBy(() -> client.deleteState("statestore", "it-k", entry.etag()))
                .isInstanceOf(DaprEtagMismatchException.class);
        client.deleteState("statestore", "it-k", client.getState("statestore", "it-k").orElseThrow().etag());
        assertThat(client.getState("statestore", "it-k")).isEmpty();
        client.deleteState("statestore", "it-k", null);
    }

    @Test
    void bindingBytesRoundTripAndLandRawOnDisk() throws IOException {
        byte[] data = new byte[1024 * 1024];
        new Random(1).nextBytes(data);

        client.invokeBinding("blobs", "create", data, Map.of("fileName", "it-object"));

        assertThat(Files.readAllBytes(daprd.blobsDir().resolve("it-object"))).isEqualTo(data);
        assertThat(client.invokeBinding("blobs", "get", null, Map.of("fileName", "it-object"))).isEqualTo(data);
        client.invokeBinding("blobs", "delete", null, Map.of("fileName", "it-object"));
        assertThatThrownBy(() -> client.invokeBinding("blobs", "get", null, Map.of("fileName", "it-object")))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isEqualTo("ERR_INVOKE_OUTPUT_BINDING"));
    }

    @Test
    void aRequestOverTheDefaultBodyLimitIsRefused() {
        byte[] data = new byte[4 * 1024 * 1024];

        assertThatThrownBy(() -> client.invokeBinding("blobs", "create", data, Map.of("fileName", "too-big")))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(400));
    }

    @Test
    void aPublishedCloudEventReachesTheSubscriberUnchanged() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        DaprEventPublisher publisher = new DaprEventPublisher(client, "pubsub", mapper);

        publisher.publish(TOPIC, new CloudEvent("it-1", "artifactory//it", "artifactory.repository.created",
                "repos/libs-release", "https://schema.example/v1", Map.of("repoKey", "libs-release"),
                Map.of()), "repos/libs-release");

        byte[] delivered = RECEIVED.poll(15, TimeUnit.SECONDS);
        assertThat(delivered).as("event delivered to the subscriber").isNotNull();
        JsonNode event = mapper.readTree(delivered);
        assertThat(event.get("id").asText()).isEqualTo("it-1");
        assertThat(event.get("source").asText()).isEqualTo("artifactory//it");
        assertThat(event.get("type").asText()).isEqualTo("artifactory.repository.created");
        assertThat(event.get("subject").asText()).isEqualTo("repos/libs-release");
        assertThat(event.get("dataschema").asText()).isEqualTo("https://schema.example/v1");
        assertThat(event.get("data").get("repoKey").asText()).isEqualTo("libs-release");
        assertThat(event.get("topic").asText()).isEqualTo(TOPIC);
    }

    @Test
    void theSidecarIsHealthy() {
        assertThat(client.isHealthy()).isTrue();
    }
}
