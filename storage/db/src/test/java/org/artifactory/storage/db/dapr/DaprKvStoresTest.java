package org.artifactory.storage.db.dapr;

import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.state.DaprKvTable;
import org.artifactory.storage.db.fs.service.ConfigsServiceImpl;
import org.artifactory.storage.db.keys.model.DbTrustedKey;
import org.jfrog.storage.wrapper.BlobWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S7 stores: error paths and details the parity scenario does not reach. */
class DaprKvStoresTest {

    private final InMemoryDaprClient dapr = new InMemoryDaprClient();
    private final DaprConfigsStore configs =
            new DaprConfigsStore(new DaprKvTable(dapr, "statestore", DaprConfigsStore.TABLE));

    @Test
    void anUnreachableSidecarIsAnSqlExceptionForTheCallersErrorHandling() throws IOException {
        URI dead;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            dead = URI.create("http://127.0.0.1:" + socket.getLocalPort());
        }
        HttpDaprClient client = new HttpDaprClient(dead, null, Duration.ofSeconds(2));
        DaprConfigsStore store = new DaprConfigsStore(new DaprKvTable(client, "statestore", "configs"));
        DaprSystemStatesStore states = new DaprSystemStatesStore(client, "statestore");
        DaprTrustedKeysStore keys = new DaprTrustedKeysStore(new DaprKvTable(client, "statestore", "trusted_keys"));

        List<SqlCall> calls = List.of(() -> store.hasConfig("a"), () -> store.loadConfig("a"),
                () -> store.createConfig("a", "d", 1), () -> store.updateConfig("a", "d", 1),
                () -> store.deleteConfig("a"), () -> store.deleteConfig("a%", 1),
                () -> states.findByUseCaseSince("u", 0), () -> states.upsert("u", "i", 1, "n", null, null),
                () -> states.deleteByUseCaseAndId("u", "i"), () -> states.deleteByUseCaseOlderThan("u", 1),
                keys::findAll, () -> keys.findById("k"), keys::deleteAll, () -> keys.delete("k"));
        for (SqlCall call : calls) {
            assertThatThrownBy(call::run).isInstanceOf(SQLException.class)
                    .hasMessageContaining("Dapr state store")
                    .hasCauseInstanceOf(DaprException.class);
        }
    }

    @Test
    void theConfigsServiceRunsOnTheDaprStore() throws Exception {
        ConfigsServiceImpl service = new ConfigsServiceImpl();
        ReflectionTestUtils.setField(service, "configsDao", configs);

        service.addConfig("artifactory.config.xml", "<config v=1/>", 100);
        assertThatThrownBy(() -> service.addConfig("artifactory.config.xml", "<dup/>", 101))
                .isInstanceOf(IllegalStateException.class);
        // the descriptor's optimistic update: the etag-guarded compare of last_modified
        assertThat(service.updateConfigIfLastModificationMatch("artifactory.config.xml", "<config v=2/>", 100, 200))
                .isTrue();
        assertThat(service.updateConfigIfLastModificationMatch("artifactory.config.xml", "<config v=3/>", 100, 300))
                .isFalse();
        assertThat(service.getConfig("artifactory.config.xml")).isEqualTo("<config v=2/>");

        service.backupConfig("artifactory.config.xml", 150);
        assertThat(service.getConfig("artifactory.config.xml_backup_150")).isEqualTo("<config v=2/>");
        service.deleteConfig("artifactory.config.xml_backup_%", 151);
        assertThat(service.hasConfig("artifactory.config.xml_backup_150")).isFalse();

        assertThat(service.addOrUpdateConfig("gc.iteration", "1", 1)).isTrue();
        assertThat(service.addOrUpdateConfig("gc.iteration", "2", 2)).isFalse();
        byte[] binary = {0, 1, 2, (byte) 0xff};
        assertThat(service.addOrUpdateConfig("blob", new ByteArrayInputStream(binary), binary.length, 1)).isTrue();
        assertThat(service.addOrUpdateConfig("blob", new ByteArrayInputStream(binary, 0, 2), 2, 5)).isFalse();
        assertThat(service.getStreamConfig("blob").readAllBytes()).containsExactly(0, 1);
        assertThat(service.deleteConfig("gc.iteration")).isEqualTo(1);
        assertThat(service.getConfig("gc.iteration")).isNull();
        assertThatThrownBy(() -> service.updateConfig("gc.iteration", "3", 3))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void likePatternsFollowSql() {
        assertThat(DaprConfigsStore.like("a_b%").matcher("aXb").matches()).isTrue();
        assertThat(DaprConfigsStore.like("a_b%").matcher("aXbanything\nelse").matches()).isTrue();
        assertThat(DaprConfigsStore.like("a_b%").matcher("ab").matches()).isFalse();
        assertThat(DaprConfigsStore.like("a.b").matcher("aXb").matches()).isFalse();
        assertThat(DaprConfigsStore.like("a.b").matcher("a.b").matches()).isTrue();
        assertThat(DaprConfigsStore.like("x[y]*").matcher("x[y]*").matches()).isTrue();
        assertThat(DaprConfigsStore.like("%").matcher("").matches()).isTrue();
        assertThat(DaprConfigsStore.like("Name").matcher("name").matches()).isFalse();
    }

    @Test
    void aKnownBlobLengthBoundsTheReadAsJdbcDoes() throws Exception {
        byte[] data = "0123456789".getBytes(StandardCharsets.UTF_8);
        configs.createConfig("bounded", new BlobWrapper(new ByteArrayInputStream(data), 4), 1);
        assertThat(configs.loadConfig("bounded")).isEqualTo("0123");
        assertThat(dapr.getState("statestore", "configs:bounded")).isPresent();
    }

    @Test
    void anUnreadableBlobIsAnSqlException() {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("disk gone");
            }
        };
        assertThatThrownBy(() -> configs.createConfig("x", new BlobWrapper(broken), 1))
                .isInstanceOf(SQLException.class).hasMessageContaining("disk gone");
    }

    @Test
    void rowsThatAreNotJsonAreReportedWithTheirTable() throws Exception {
        configs.createConfig("a", "d", 1);
        dapr.saveState("statestore", "configs:a", "\"not an object\"");
        // a JSON string is a value without fields: no data, last modified 0
        assertThat(configs.loadConfig("a")).isEmpty();
        assertThat(configs.updateConfigWithExpectedLastModification("a", 0, 2, new BlobWrapper("d2"))).isEqualTo(1);

        DaprSystemStatesStore states = new DaprSystemStatesStore(dapr, "statestore");
        states.upsert("u", "i", 1, "n", null, null);
        DaprTrustedKeysStore keys =
                new DaprTrustedKeysStore(new DaprKvTable(dapr, "statestore", DaprTrustedKeysStore.TABLE));
        keys.create(DbTrustedKey.builder().kid("k").trustedKey("t").fingerprint("f").type("PGP").alias("a")
                .issued(1L).expiry(0L).build());
        for (String key : List.of("configs:a", "system_states.u:i", "trusted_keys:k")) {
            // what a broken writer could leave behind; the JSON check is the state store's, so bypass it
            dapr.saveState("statestore", key, "{broken");
        }
        assertThatThrownBy(() -> configs.loadConfig("a")).isInstanceOf(SQLException.class)
                .hasMessageContaining("config row a");
        assertThatThrownBy(() -> states.findByUseCaseSince("u", 0)).isInstanceOf(SQLException.class)
                .hasMessageContaining("system state i");
        assertThatThrownBy(() -> keys.findById("k")).isInstanceOf(SQLException.class)
                .hasMessageContaining("trusted key k");
    }

    @Test
    void useCaseNamesCannotCollideThroughTheKeyDelimiters() throws Exception {
        DaprSystemStatesStore states = new DaprSystemStatesStore(dapr, "statestore");
        states.upsert("a:b", "c", 1, "n", null, null);
        states.upsert("a", "b:c", 2, "n", null, null);
        assertThat(states.findByUseCaseSince("a:b", 0)).extracting(r -> r.id()).containsExactly("c");
        assertThat(states.findByUseCaseSince("a", 0)).extracting(r -> r.id()).containsExactly("b:c");
        assertThat(states.table("a#b").getTable()).isEqualTo("system_states.a%23b");
    }

    @FunctionalInterface
    private interface SqlCall {
        void run() throws Exception;
    }
}
