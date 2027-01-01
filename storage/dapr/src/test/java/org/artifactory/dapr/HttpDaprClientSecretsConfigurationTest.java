package org.artifactory.dapr;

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
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D6: secrets and configuration over daprd's HTTP API (fake daprd on loopback: real HTTP, no sidecar). */
class HttpDaprClientSecretsConfigurationTest {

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
    void readsEveryKeyOfASecret() {
        daprd.backend().putSecret("secretstore", "artifactory",
                Map.of("shared.security.masterKey", "k1", "shared.database.password", "p w"));

        assertThat(client.getSecret("secretstore", "artifactory"))
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("shared.security.masterKey", "k1", "shared.database.password", "p w"));
        FakeDaprdServer.Recorded get = daprd.requests().get(0);
        assertThat(get.method()).isEqualTo("GET");
        assertThat(get.path()).isEqualTo("/v1.0/secrets/secretstore/artifactory");
        assertThat(get.headers()).containsEntry("dapr-api-token", "s3cret");
    }

    @Test
    void absentSecretAndAbsentStoreFailWithDaprsCodes() {
        daprd.backend().putSecret("secretstore", "other", Map.of("a", "b"));

        assertThatThrownBy(() -> client.getSecret("secretstore", "artifactory"))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(500))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isEqualTo("ERR_SECRET_GET"));
        assertThatThrownBy(() -> client.getSecret("nostore", "artifactory"))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(401))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode())
                        .isEqualTo("ERR_SECRET_STORE_NOT_FOUND"));
    }

    @Test
    void readsNamedOrAllConfigurationItems() {
        daprd.backend().putConfiguration("configstore", "artifactory.a", "1");
        daprd.backend().putConfiguration("configstore", "artifactory.b c", "2");

        assertThat(client.getConfiguration("configstore", List.of("artifactory.a", "absent")))
                .containsExactlyEntriesOf(Map.of("artifactory.a", "1"));
        assertThat(daprd.requests().get(0).query()).isEqualTo("key=artifactory.a&key=absent");
        assertThat(client.getConfiguration("configstore", List.of()))
                .containsExactlyInAnyOrderEntriesOf(Map.of("artifactory.a", "1", "artifactory.b c", "2"));
        assertThat(daprd.requests().get(1).path()).isEqualTo("/v1.0/configuration/configstore");
        assertThat(daprd.requests().get(1).query()).isNull();

        daprd.backend().removeConfiguration("configstore", "artifactory.a");
        daprd.backend().removeConfiguration("nostore", "x");
        assertThat(client.getConfiguration("configstore", List.of())).containsOnlyKeys("artifactory.b c");
    }

    @Test
    void absentConfigurationStoreFails() {
        assertThatThrownBy(() -> client.getConfiguration("nostore", List.of("a")))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(400))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode())
                        .isEqualTo("ERR_CONFIGURATION_STORE_NOT_FOUND"));
    }

    @Test
    void emptyNonObjectAndNonJsonAnswers() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1.0/secrets/s/empty", ex -> answer(ex, 200, ""));
        server.createContext("/v1.0/secrets/s/array", ex -> answer(ex, 200, "[1]"));
        server.createContext("/v1.0/secrets/s/garbage", ex -> answer(ex, 200, "not json"));
        server.start();
        try {
            HttpDaprClient c = new HttpDaprClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    null, Duration.ofSeconds(5));
            assertThat(c.getSecret("s", "empty")).isEmpty();
            assertThat(c.getSecret("s", "array")).isEmpty();
            assertThatThrownBy(() -> c.getSecret("s", "garbage"))
                    .isInstanceOf(DaprException.class)
                    .hasMessageContaining("not JSON");
        } finally {
            server.stop(0);
        }
    }

    private static void answer(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }
}
