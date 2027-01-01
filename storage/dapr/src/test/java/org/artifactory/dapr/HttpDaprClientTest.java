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
    void replaceIsACompareAndSetOnTheEtag() throws Exception {
        client.saveState("statestore", "k", "1");
        String etag = client.getState("statestore", "k").orElseThrow().etag();

        client.saveState("statestore", "k", "2", etag, null);

        assertThat(client.getState("statestore", "k").orElseThrow().valueJson()).isEqualTo("2");
        assertThatThrownBy(() -> client.saveState("statestore", "k", "3", etag, null))
                .isInstanceOf(DaprEtagMismatchException.class);
        assertThatThrownBy(() -> client.saveState("statestore", "absent", "3", etag, null))
                .isInstanceOf(DaprEtagMismatchException.class);
        JsonNode body = mapper.readTree(daprd.requests().get(2).body());
        assertThat(body.get(0).get("etag").asText()).isEqualTo(etag);
        assertThat(body.get(0).get("options").get("concurrency").asText()).isEqualTo("first-write");
        assertThat(client.getState("statestore", "k").orElseThrow().valueJson()).isEqualTo("2");
    }

    @Test
    void jsonBindingDataTravelsAsADocumentNotBase64() throws Exception {
        InMemoryDaprClient s3 = new InMemoryDaprClient("key");
        try (FakeDaprdServer server = new FakeDaprdServer(s3)) {
            HttpDaprClient c = new HttpDaprClient(server.endpoint(), null, Duration.ofSeconds(5));
            for (String name : new String[] {"a/1", "a/2", "a/3", "b/1"}) {
                c.invokeBinding("s3", "create", new byte[] {7}, Map.of("key", name));
            }

            JsonNode page = mapper.readTree(c.invokeBindingJson("s3", "list",
                    "{\"prefix\":\"a/\",\"maxResults\":2,\"marker\":\"\"}", Map.of()));
            JsonNode rest = mapper.readTree(c.invokeBindingJson("s3", "list",
                    "{\"prefix\":\"a/\",\"marker\":\"a/2\"}", Map.of()));

            assertThat(page.path("Contents").findValuesAsText("Key")).containsExactly("a/1", "a/2");
            assertThat(page.path("IsTruncated").asBoolean()).isTrue();
            assertThat(page.path("NextMarker").isNull()).isTrue();
            assertThat(rest.path("Contents").findValuesAsText("Key")).containsExactly("a/3");
            assertThat(rest.path("Contents").get(0).path("Size").asInt()).isEqualTo(1);
            JsonNode sent = mapper.readTree(server.requests().get(4).body());
            assertThat(sent.get("data").get("maxResults").asInt()).isEqualTo(2);
            assertThat(mapper.readTree(c.invokeBindingJson("s3", "list", null, Map.of())).path("Contents"))
                    .hasSize(4);
        }
        assertThatThrownBy(() -> client.invokeBindingJson("blobs", "list", "{not json", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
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
