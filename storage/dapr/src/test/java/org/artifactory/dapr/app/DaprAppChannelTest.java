package org.artifactory.dapr.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.app.DaprAppChannel.DeliveryStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S12.1: the application channel answers daprd's callbacks the way daprd 1.19.3 expects (over real HTTP). */
class DaprAppChannelTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private DaprAppChannel channel;

    @BeforeEach
    void start() throws Exception {
        channel = DaprAppChannel.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), null);
    }

    @AfterEach
    void stop() {
        channel.close();
    }

    @Test
    void jobTriggersReachTheirHandlerWithTheJobData() throws Exception {
        List<String> triggers = new CopyOnWriteArrayList<>();
        channel.onJob("gc", (name, data) -> triggers.add(name + "=" + data));
        channel.onJob("empty", (name, data) -> triggers.add(name + "=" + data));

        assertThat(post("/job/gc", "{\"workflow\":\"gc\"}").statusCode()).isEqualTo(200);
        assertThat(post("/job/empty", "").statusCode()).isEqualTo(200);

        assertThat(triggers).containsExactly("gc={\"workflow\":\"gc\"}", "empty=null");
    }

    @Test
    void aFailingJobAnswers500SoTheSchedulerRetriesAndAnUnknownJob404() throws Exception {
        channel.onJob("gc", (name, data) -> {
            throw new IllegalStateException("context not ready");
        });

        assertThat(post("/job/gc", "{}").statusCode()).isEqualTo(500);
        assertThat(post("/job/other", "{}").statusCode()).isEqualTo(404);
        assertThat(get("/job/gc").statusCode()).isEqualTo(404);
        assertThat(get("/dapr/config").statusCode()).isEqualTo(404);
    }

    @Test
    void subscriptionsArePublishedOnDaprSubscribe() throws Exception {
        channel.subscribe("pubsub", "events", "/events", event -> DeliveryStatus.SUCCESS);
        channel.bulkSubscribe("pubsub", "queue", "/queue", 50, 500, entries -> Map.of());

        HttpResponse<String> response = get("/dapr/subscribe");
        JsonNode doc = mapper.readTree(response.body());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(doc).hasSize(2);
        assertThat(doc.get(0).get("pubsubname").asText()).isEqualTo("pubsub");
        assertThat(doc.get(0).get("topic").asText()).isEqualTo("events");
        assertThat(doc.get(0).get("route").asText()).isEqualTo("/events");
        assertThat(doc.get(0).has("bulkSubscribe")).isFalse();
        JsonNode bulk = doc.get(1).get("bulkSubscribe");
        assertThat(bulk.get("enabled").asBoolean()).isTrue();
        assertThat(bulk.get("maxMessagesCount").asInt()).isEqualTo(50);
        assertThat(bulk.get("maxAwaitDurationMs").asInt()).isEqualTo(500);
        assertThat(channel.subscriptions()).hasSize(2);
    }

    @Test
    void eventsAreAnsweredWithTheHandlersStatusAndFailuresAskForRetry() throws Exception {
        channel.subscribe("pubsub", "events", "/events", DaprAppChannelTest::answer);

        assertThat(status(post("/events", "{\"id\":\"1\",\"data\":\"ok\"}"))).isEqualTo("SUCCESS");
        assertThat(status(post("/events", "{\"id\":\"2\",\"data\":\"drop\"}"))).isEqualTo("DROP");
        assertThat(status(post("/events", "{\"id\":\"3\",\"data\":\"boom\"}"))).isEqualTo("RETRY");
        assertThat(status(post("/events", "not json"))).isEqualTo("DROP");
        assertThat(status(post("/events", "[1]"))).isEqualTo("DROP");
    }

    @Test
    void bulkDeliveriesGetOneStatusPerEntryAndMissingOnesRetry() throws Exception {
        channel.bulkSubscribe("pubsub", "queue", "/queue", 10, 100, entries -> Map.of(
                entries.get(0).entryId(), DeliveryStatus.SUCCESS,
                entries.get(1).entryId(), DeliveryStatus.DROP));

        JsonNode answer = mapper.readTree(post("/queue", "{\"entries\":["
                + "{\"entryId\":\"a\",\"event\":{\"id\":\"1\",\"data\":1}},"
                + "{\"entryId\":\"b\",\"event\":{\"id\":\"2\",\"data\":2}},"
                + "{\"entryId\":\"c\",\"event\":{\"id\":\"3\",\"data\":3}}]}").body());

        assertThat(answer.get("statuses")).hasSize(3);
        assertThat(answer.get("statuses").get(0).get("entryId").asText()).isEqualTo("a");
        assertThat(answer.get("statuses").get(0).get("status").asText()).isEqualTo("SUCCESS");
        assertThat(answer.get("statuses").get(1).get("status").asText()).isEqualTo("DROP");
        assertThat(answer.get("statuses").get(2).get("status").asText()).isEqualTo("RETRY");
    }

    @Test
    void aFailingBulkHandlerRetriesTheWholeBatch() throws Exception {
        channel.bulkSubscribe("pubsub", "queue", "/queue", 10, 100, entries -> {
            throw new IllegalStateException("db down");
        });

        JsonNode answer = mapper.readTree(post("/queue", "{\"entries\":["
                + "{\"entryId\":\"a\",\"event\":{}},{\"entryId\":\"b\",\"event\":{}}]}").body());

        assertThat(answer.get("statuses").findValuesAsText("status")).containsExactly("RETRY", "RETRY");
    }

    @Test
    void routesMustBeUniqueAndOutsideTheReservedPaths() {
        channel.subscribe("pubsub", "a", "/a", event -> DeliveryStatus.SUCCESS);

        assertThatThrownBy(() -> channel.subscribe("pubsub", "b", "/a", event -> DeliveryStatus.SUCCESS))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already");
        assertThatThrownBy(() -> channel.subscribe("pubsub", "b", "b", event -> DeliveryStatus.SUCCESS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> channel.subscribe("pubsub", "b", "/job/b", event -> DeliveryStatus.SUCCESS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> channel.subscribe("pubsub", "b", "/dapr/b", event -> DeliveryStatus.SUCCESS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> channel.bulkSubscribe("pubsub", "b", "/b", 0, 0, entries -> Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> channel.subscribe("pubsub", "b", "/b", null))
                .isInstanceOf(NullPointerException.class);
        assertThat(channel.port()).isPositive();
    }

    private static DeliveryStatus answer(JsonNode event) {
        String data = event.get("data").asText();
        if ("boom".equals(data)) {
            throw new IllegalStateException("boom");
        }
        return "drop".equals(data) ? DeliveryStatus.DROP : DeliveryStatus.SUCCESS;
    }

    private String status(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        return mapper.readTree(response.body()).get("status").asText();
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + channel.port() + path);
    }
}
