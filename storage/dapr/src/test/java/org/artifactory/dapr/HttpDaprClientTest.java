package org.artifactory.dapr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D1: the HTTP client speaks daprd's HTTP API (fake daprd on loopback: real HTTP, no sidecar). */
class HttpDaprClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private FakeDaprdServer daprd;
    private HttpDaprClient client;

    @BeforeEach
    void start() throws IOException {
        daprd = new FakeDaprdServer(new InMemoryDaprClient());
        client = new HttpDaprClient(daprd.endpoint(), "s3cret", Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        daprd.close();
    }

    @Test
    void stateRoundTripsJsonAndReturnsTheEtag() throws Exception {
        assertThat(client.getState("statestore", "k")).isEmpty();

        client.saveState("statestore", "k", "{\"v\":1}");
        StateEntry entry = client.getState("statestore", "k").orElseThrow();

        assertThat(mapper.readTree(entry.valueJson())).isEqualTo(mapper.readTree("{\"v\":1}"));
        assertThat(entry.etag()).isEqualTo(daprd.backend().getState("statestore", "k").orElseThrow().etag());
        FakeDaprdServer.Recorded save = daprd.requests().get(1);
        assertThat(save.method()).isEqualTo("POST");
        assertThat(save.path()).isEqualTo("/v1.0/state/statestore");
        JsonNode body = mapper.readTree(save.body());
        assertThat(body.get(0).get("key").asText()).isEqualTo("k");
        assertThat(body.get(0).get("value").get("v").asInt()).isEqualTo(1);
        assertThat(body.get(0).has("options")).isFalse();
    }

    @Test
    void insertIsFirstWriteWithoutEtagAndLosesToAnExistingKey() throws Exception {
        client.insertState("statestore", "k", "\"first\"");

        assertThatThrownBy(() -> client.insertState("statestore", "k", "\"second\""))
                .isInstanceOf(DaprEtagMismatchException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(409))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isEqualTo("ERR_STATE_SAVE"));
        assertThat(client.getState("statestore", "k").orElseThrow().valueJson()).isEqualTo("\"first\"");
        JsonNode body = mapper.readTree(daprd.requests().get(0).body());
        assertThat(body.get(0).get("options").get("concurrency").asText()).isEqualTo("first-write");
        assertThat(body.get(0).has("etag")).isFalse();
    }

    @Test
    void deleteWithAStaleEtagIsRefusedAndWithTheCurrentOneSucceeds() {
        client.saveState("statestore", "k", "1");
        String etag = client.getState("statestore", "k").orElseThrow().etag();

        assertThatThrownBy(() -> client.deleteState("statestore", "k", "stale"))
                .isInstanceOf(DaprEtagMismatchException.class);
        client.deleteState("statestore", "k", etag);

        assertThat(client.getState("statestore", "k")).isEmpty();
        assertThat(daprd.requests().stream().filter(r -> r.method().equals("DELETE"))
                .map(r -> r.headers().get("if-match"))).containsExactly("stale", etag);
        client.deleteState("statestore", "absent", null);
    }

    @Test
    void anEtagSaveChecksTheEtagWithFirstWriteConcurrency() throws Exception {
        assertThatThrownBy(() -> client.saveState("statestore", "k", "1", "any"))
                .isInstanceOf(DaprEtagMismatchException.class);
        client.saveState("statestore", "k", "1");
        String etag = client.getState("statestore", "k").orElseThrow().etag();

        client.saveState("statestore", "k", "2", etag);
        assertThatThrownBy(() -> client.saveState("statestore", "k", "3", etag))
                .isInstanceOf(DaprEtagMismatchException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(409));

        assertThat(client.getState("statestore", "k").orElseThrow().valueJson()).isEqualTo("2");
        JsonNode body = mapper.readTree(daprd.requests().get(3).body());
        assertThat(body.get(0).get("etag").asText()).isEqualTo(etag);
        assertThat(body.get(0).get("options").get("concurrency").asText()).isEqualTo("first-write");
    }

    @Test
    void bulkGetReturnsThePresentKeysInOrder() throws Exception {
        assertThat(client.getBulkState("statestore", List.of())).isEmpty();
        assertThat(daprd.requests()).isEmpty();
        client.saveState("statestore", "b", "{\"v\":2}");
        client.saveState("statestore", "a", "{\"v\":1}");

        List<StateEntry> entries = client.getBulkState("statestore", List.of("a", "nope", "b"));

        assertThat(entries).extracting(StateEntry::key).containsExactly("a", "b");
        assertThat(entries.getFirst().valueJson()).isEqualTo("{\"v\":1}");
        assertThat(entries.getFirst().etag()).isEqualTo(daprd.backend().getState("statestore", "a").orElseThrow()
                .etag());
        FakeDaprdServer.Recorded bulk = daprd.requests().getLast();
        assertThat(bulk.path()).isEqualTo("/v1.0/state/statestore/bulk");
        assertThat(mapper.readTree(bulk.body()).get("keys")).hasSize(3);
    }

    @Test
    void aBulkItemErrorFailsTheRead() throws IOException {
        HttpServer bulk = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        bulk.createContext("/", exchange -> {
            byte[] body = "[{\"key\":\"a\",\"error\":\"store down\"}]".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        bulk.start();
        try {
            HttpDaprClient c = new HttpDaprClient(URI.create("http://127.0.0.1:" + bulk.getAddress().getPort()),
                    null, Duration.ofSeconds(5));
            assertThatThrownBy(() -> c.getBulkState("statestore", List.of("a")))
                    .isInstanceOf(DaprException.class)
                    .hasMessageContaining("store down");
        } finally {
            bulk.stop(0);
        }
    }

    @Test
    void aTransactionSendsEveryOperationAndMapsALostCheckToAnEtagMismatch() throws Exception {
        client.transact("statestore", List.of());
        assertThat(daprd.requests()).isEmpty();
        client.saveState("statestore", "old", "0");
        String etag = client.getState("statestore", "old").orElseThrow().etag();

        client.transact("statestore", List.of(StateOperation.insert("new", "{\"n\":1}"),
                StateOperation.upsert("old", "1", etag), StateOperation.upsert("free", "2", null),
                StateOperation.delete("gone", null)));

        JsonNode ops = mapper.readTree(daprd.requests().get(2).body()).get("operations");
        assertThat(daprd.requests().get(2).path()).isEqualTo("/v1.0/state/statestore/transaction");
        assertThat(ops.get(0).get("operation").asText()).isEqualTo("upsert");
        assertThat(ops.get(0).get("request").get("options").get("concurrency").asText()).isEqualTo("first-write");
        assertThat(ops.get(0).get("request").has("etag")).isFalse();
        assertThat(ops.get(1).get("request").get("etag").asText()).isEqualTo(etag);
        assertThat(ops.get(1).get("request").get("options").get("concurrency").asText()).isEqualTo("first-write");
        assertThat(ops.get(2).get("request").has("options")).isFalse();
        assertThat(ops.get(3).get("operation").asText()).isEqualTo("delete");
        assertThat(ops.get(3).get("request").has("value")).isFalse();
        assertThat(client.getState("statestore", "new")).isPresent();

        // stale etag on "old": daprd answers 500 ERR_STATE_TRANSACTION, nothing applies
        assertThatThrownBy(() -> client.transact("statestore", List.of(
                StateOperation.upsert("other", "3", null), StateOperation.upsert("old", "4", etag))))
                .isInstanceOf(DaprEtagMismatchException.class)
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isEqualTo("ERR_STATE_TRANSACTION"));
        assertThat(client.getState("statestore", "other")).isEmpty();
    }

    @Test
    void aTransactionErrorThatIsNotAnEtagMismatchStaysADaprException() throws IOException {
        HttpServer failing = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        failing.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String doc = path.contains("other")
                    ? "{\"errorCode\":\"ERR_STATE_STORE_NOT_FOUND\",\"message\":\"possible etag mismatch\"}"
                    : "{\"errorCode\":\"ERR_STATE_TRANSACTION\",\"message\":\"transactions not supported\"}";
            byte[] body = doc.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        failing.start();
        try {
            HttpDaprClient c = new HttpDaprClient(URI.create("http://127.0.0.1:" + failing.getAddress().getPort()),
                    null, Duration.ofSeconds(5));
            for (String store : List.of("statestore", "other")) {
                assertThatThrownBy(() -> c.transact(store, List.of(StateOperation.delete("k", null))))
                        .isInstanceOf(DaprException.class)
                        .isNotInstanceOf(DaprEtagMismatchException.class);
            }
        } finally {
            failing.stop(0);
        }
    }

    @Test
    void bindingDataTravelsBase64AndComesBackRaw() throws Exception {
        byte[] data = new byte[70_000];
        new Random(7).nextBytes(data);

        client.invokeBinding("blobs", "create", data, Map.of("fileName", "x.0"));
        byte[] back = client.invokeBinding("blobs", "get", null, Map.of("fileName", "x.0"));

        assertThat(back).isEqualTo(data);
        JsonNode create = mapper.readTree(daprd.requests().get(0).body());
        assertThat(create.get("operation").asText()).isEqualTo("create");
        assertThat(Base64.getDecoder().decode(create.get("data").asText())).isEqualTo(data);
        assertThat(create.get("metadata").get("fileName").asText()).isEqualTo("x.0");
        assertThat(mapper.readTree(daprd.requests().get(1).body()).has("data")).isFalse();
    }

    @Test
    void aBindingErrorCarriesDaprsStatusAndErrorCode() {
        assertThatThrownBy(() -> client.invokeBinding("blobs", "get", null, Map.of("fileName", "absent")))
                .isInstanceOf(DaprException.class)
                .isNotInstanceOf(DaprEtagMismatchException.class)
                .hasMessageContaining("file not found")
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(500))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isEqualTo("ERR_INVOKE_OUTPUT_BINDING"));
    }

    @Test
    void aBodyOverTheSidecarLimitIsRejectedAsDaprdDoes() {
        byte[] big = new byte[FakeDaprdServer.MAX_BODY];

        assertThatThrownBy(() -> client.invokeBinding("blobs", "create", big, Map.of("fileName", "big")))
                .isInstanceOf(DaprException.class)
                .hasMessageContaining("stream too large");
    }

    @Test
    void publishSendsTheBodyContentTypeAndMetadataQuery() {
        byte[] event = "{\"specversion\":\"1.0\"}".getBytes(StandardCharsets.UTF_8);

        client.publish("pubsub", "artifactory.mb_repository", event, "application/cloudevents+json",
                Map.of("partitionKey", "repos/a b"));

        InMemoryDaprClient.Message message = daprd.backend().published().getFirst();
        assertThat(message.topic()).isEqualTo("artifactory.mb_repository");
        assertThat(message.body()).isEqualTo(event);
        assertThat(message.contentType()).isEqualTo("application/cloudevents+json");
        assertThat(message.metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "repos/a b"));
        assertThat(daprd.requests().getFirst().query()).isEqualTo("metadata.partitionKey=repos%2Fa+b");
    }

    @Test
    void publishToAnUnknownPubsubFails() {
        assertThatThrownBy(() -> client.publish("nosuch", "t", new byte[0], "application/json", Map.of()))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(404))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isEqualTo("ERR_PUBSUB_NOT_FOUND"));
    }

    @Test
    void everyRequestCarriesTheApiTokenAndKeysArePathEncoded() {
        client.saveState("statestore", "a b/c", "1");
        assertThat(client.getState("statestore", "a b/c")).isPresent();

        assertThat(daprd.requests()).allSatisfy(r -> assertThat(r.headers().get("dapr-api-token")).isEqualTo("s3cret"));
        assertThat(daprd.requests().get(1).path()).isEqualTo("/v1.0/state/statestore/a%20b%2Fc");
        HttpDaprClient anonymous = new HttpDaprClient(daprd.endpoint(), " ", Duration.ofSeconds(5));
        anonymous.getState("statestore", "k");
        assertThat(daprd.requests().getLast().headers()).doesNotContainKey("dapr-api-token");
    }

    @Test
    void healthFollowsTheSidecar() {
        assertThat(client.isHealthy()).isTrue();
        daprd.backend().setHealthy(false);
        assertThat(client.isHealthy()).isFalse();
    }

    @Test
    void anUnreachableSidecarIsADaprExceptionWithoutStatus() throws IOException {
        URI dead;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            dead = URI.create("http://127.0.0.1:" + socket.getLocalPort());
        }
        HttpDaprClient unreachable = new HttpDaprClient(dead, null, Duration.ofSeconds(2));

        assertThat(unreachable.isHealthy()).isFalse();
        assertThatThrownBy(() -> unreachable.getState("statestore", "k"))
                .isInstanceOf(DaprException.class)
                .hasMessageContaining("unreachable")
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(-1))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isNull());
    }

    @Test
    void anErrorBodyThatIsNotADaprDocumentIsKeptAsTheMessage() throws IOException {
        HttpServer plain = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        plain.createContext("/", exchange -> {
            byte[] body = "upstream proxy error".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(502, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        plain.start();
        try {
            HttpDaprClient viaProxy = new HttpDaprClient(URI.create("http://127.0.0.1:" + plain.getAddress().getPort()),
                    null, Duration.ofSeconds(5));
            assertThatThrownBy(() -> viaProxy.saveState("statestore", "k", "1"))
                    .isInstanceOf(DaprException.class)
                    .hasMessageContaining("HTTP 502: upstream proxy error")
                    .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isNull());
        } finally {
            plain.stop(0);
        }
    }

    @Test
    void aStateValueMustBeJson() {
        assertThatThrownBy(() -> client.saveState("statestore", "k", "not json"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not JSON");
    }

    @Test
    void anInterruptedCallerGetsADaprExceptionAndKeepsItsInterruptFlag() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> client.getState("statestore", "k"))
                    .isInstanceOf(DaprException.class)
                    .hasMessageContaining("Interrupted");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            Thread.currentThread().interrupt();
            assertThat(client.isHealthy()).isFalse();
            assertThat(Thread.interrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void theEndpointComesFromTheEnvironmentAsInTheDaprSdks() {
        Duration t = Duration.ofSeconds(1);
        assertThat(HttpDaprClient.fromEnvironment(Map.of(), null, t).getBase())
                .isEqualTo(URI.create("http://127.0.0.1:3500"));
        assertThat(HttpDaprClient.fromEnvironment(Map.of("DAPR_HTTP_PORT", " 3600 "), "", t).getBase())
                .isEqualTo(URI.create("http://127.0.0.1:3600"));
        assertThat(HttpDaprClient.fromEnvironment(Map.of("DAPR_HTTP_ENDPOINT", "https://dapr.example:443/",
                "DAPR_HTTP_PORT", "3600"), " ", t).getBase()).isEqualTo(URI.create("https://dapr.example:443"));
        assertThat(HttpDaprClient.fromEnvironment(Map.of("DAPR_HTTP_ENDPOINT", "https://dapr.example"),
                "http://10.0.0.1:3501", t).getBase()).isEqualTo(URI.create("http://10.0.0.1:3501"));
    }
}
