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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S12.1, S12.2: the jobs API and compare-and-set/ttl state writes over real HTTP against the fake daprd. */
class HttpDaprClientJobsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private FakeDaprdServer daprd;
    private HttpDaprClient client;

    @BeforeEach
    void start() throws IOException {
        daprd = new FakeDaprdServer(new InMemoryDaprClient());
        client = new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        daprd.close();
    }

    @Test
    void schedulesReadsAndDeletesAJob() throws Exception {
        client.scheduleJob("gc", new DaprJob("0 0 */4 * * *", "10s", 5, "24h", "{\"workflow\":\"gc\"}"), false);

        FakeDaprdServer.Recorded post = daprd.requests().get(0);
        assertThat(post.method()).isEqualTo("POST");
        assertThat(post.path()).isEqualTo("/v1.0/jobs/gc");
        JsonNode body = mapper.readTree(post.body());
        assertThat(body.get("schedule").asText()).isEqualTo("0 0 */4 * * *");
        assertThat(body.get("dueTime").asText()).isEqualTo("10s");
        assertThat(body.get("repeats").asInt()).isEqualTo(5);
        assertThat(body.get("ttl").asText()).isEqualTo("24h");
        assertThat(body.get("data").get("workflow").asText()).isEqualTo("gc");
        assertThat(body.has("overwrite")).isFalse();

        DaprJob read = client.getJob("gc").orElseThrow();
        assertThat(read.schedule()).isEqualTo("0 0 */4 * * *");
        assertThat(read.repeats()).isEqualTo(5);
        assertThat(read.ttl()).isEqualTo("24h");
        assertThat(mapper.readTree(read.dataJson())).isEqualTo(mapper.readTree("{\"workflow\":\"gc\"}"));

        client.deleteJob("gc");
        assertThat(client.getJob("gc")).isEmpty();
        client.deleteJob("gc");
    }

    @Test
    void aDuplicateNameFailsUnlessOverwriting() throws Exception {
        client.scheduleJob("gc", DaprJob.recurring("@every 1h", null), false);

        assertThatThrownBy(() -> client.scheduleJob("gc", DaprJob.recurring("@every 2h", null), false))
                .isInstanceOf(DaprJobExistsException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(409));

        client.scheduleJob("gc", DaprJob.recurring("@every 2h", null).withDueTime("1s"), true);
        assertThat(mapper.readTree(daprd.requests().get(2).body()).get("overwrite").asBoolean()).isTrue();
        DaprJob job = client.getJob("gc").orElseThrow();
        assertThat(job.schedule()).isEqualTo("@every 2h");
        assertThat(job.dueTime()).isEqualTo("1s");
        assertThat(job.dataJson()).isNull();
        assertThat(job.repeats()).isNull();
    }

    @Test
    void aOneShotJobHasNoSchedule() {
        client.scheduleJob("once", DaprJob.once("5s", "\"x\""), false);

        DaprJob job = client.getJob("once").orElseThrow();
        assertThat(job.schedule()).isNull();
        assertThat(job.dueTime()).isEqualTo("5s");
        assertThat(job.dataJson()).isEqualTo("\"x\"");
    }

    @Test
    void aJobNeedsAScheduleOrADueTime() {
        assertThatThrownBy(() -> new DaprJob(null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DaprJob.recurring(null, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void getJobPassesOtherErrorsThrough() throws Exception {
        try (Stub stub = new Stub(500, "{\"errorCode\":\"DAPR_SCHEDULER_GET_JOB\",\"message\":\"scheduler down\"}")) {
            HttpDaprClient c = new HttpDaprClient(stub.endpoint(), null, Duration.ofSeconds(5));
            assertThatThrownBy(() -> c.getJob("gc")).isInstanceOf(DaprException.class)
                    .hasMessageContaining("scheduler down");
        }
        try (Stub stub = new Stub(404, "")) {
            HttpDaprClient c = new HttpDaprClient(stub.endpoint(), null, Duration.ofSeconds(5));
            assertThat(c.getJob("gc")).isEmpty();
        }
        try (Stub stub = new Stub(200, "not json")) {
            HttpDaprClient c = new HttpDaprClient(stub.endpoint(), null, Duration.ofSeconds(5));
            assertThatThrownBy(() -> c.getJob("gc")).isInstanceOf(DaprException.class)
                    .hasMessageContaining("not JSON");
        }
        try (Stub stub = new Stub(200, "{\"schedule\":\"@daily\",\"data\":{\"k\":1}}")) {
            HttpDaprClient c = new HttpDaprClient(stub.endpoint(), null, Duration.ofSeconds(5));
            assertThat(c.getJob("gc").orElseThrow().dataJson()).isEqualTo("{\"k\":1}");
        }
        try (Stub stub = new Stub(200, "{\"schedule\":\"@daily\",\"data\":null}")) {
            HttpDaprClient c = new HttpDaprClient(stub.endpoint(), null, Duration.ofSeconds(5));
            assertThat(c.getJob("gc").orElseThrow().dataJson()).isNull();
        }
    }

    @Test
    void compareAndSetWritesOnlyOverTheCurrentEtag() throws Exception {
        client.saveState("statestore", "k", "{\"n\":1}");
        String etag = client.getState("statestore", "k").orElseThrow().etag();

        client.saveState("statestore", "k", "{\"n\":2}", etag, null);
        JsonNode item = mapper.readTree(daprd.requests().get(2).body()).get(0);
        assertThat(item.get("etag").asText()).isEqualTo(etag);
        assertThat(item.get("options").get("concurrency").asText()).isEqualTo("first-write");
        assertThat(item.has("metadata")).isFalse();

        assertThatThrownBy(() -> client.saveState("statestore", "k", "{\"n\":3}", etag, null))
                .isInstanceOf(DaprEtagMismatchException.class);
        assertThatThrownBy(() -> client.saveState("statestore", "absent", "{}", "1", null))
                .isInstanceOf(DaprEtagMismatchException.class);
        assertThat(client.getState("statestore", "k").orElseThrow().valueJson()).isEqualTo("{\"n\":2}");
    }

    @Test
    void ttlIsSentInWholeSecondsAndExpiresTheEntry() throws Exception {
        ManualClock clock = new ManualClock();
        daprd.backend().setClock(clock);

        client.saveState("statestore", "t", "1", null, Duration.ofMillis(1500));

        JsonNode item = mapper.readTree(daprd.requests().get(0).body()).get(0);
        assertThat(item.get("metadata").get("ttlInSeconds").asText()).isEqualTo("2");
        assertThat(item.has("etag")).isFalse();
        assertThat(item.has("options")).isFalse();
        assertThat(client.getState("statestore", "t")).isPresent();
        clock.advance(Duration.ofSeconds(2));
        assertThat(client.getState("statestore", "t")).isEmpty();
        assertThat(daprd.backend().stateKeys("statestore")).isEmpty();
    }

    @Test
    void ttlSecondsRoundUpToAtLeastOne() {
        assertThat(HttpDaprClient.ttlSeconds(Duration.ZERO)).isEqualTo(1);
        assertThat(HttpDaprClient.ttlSeconds(Duration.ofMillis(1))).isEqualTo(1);
        assertThat(HttpDaprClient.ttlSeconds(Duration.ofSeconds(60))).isEqualTo(60);
        assertThat(HttpDaprClient.ttlSeconds(Duration.ofMillis(60_001))).isEqualTo(61);
    }

    /** Answers every request with one fixed status and body. */
    private static final class Stub implements AutoCloseable {
        private final HttpServer server;

        Stub(int status, String body) throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            server.createContext("/", exchange -> {
                exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) {
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                }
                exchange.close();
            });
            server.start();
        }

        URI endpoint() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
