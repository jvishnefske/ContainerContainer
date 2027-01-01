package org.artifactory.dapr.state;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.StateEntry;
import org.artifactory.dapr.StateOperation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S7: the KV table keeps rows and index consistent under races, over the fake and over HTTP to a fake daprd. */
class DaprKvTableTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryDaprClient backend = new InMemoryDaprClient();
    private FakeDaprdServer daprd;

    @AfterEach
    void stop() {
        if (daprd != null) {
            daprd.close();
        }
    }

    private DaprClient client(String transport) throws IOException {
        if ("http".equals(transport)) {
            daprd = new FakeDaprdServer(backend);
            return new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(5));
        }
        return backend;
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "http"})
    void insertGetUpdateDeleteKeepTheIndex(String transport) throws Exception {
        DaprKvTable table = new DaprKvTable(client(transport), "statestore", "configs");

        assertThat(table.get("a")).isEmpty();
        assertThat(table.list()).isEmpty();
        assertThat(table.insert("a", "{\"v\":1}")).isTrue();
        assertThat(table.insert("a", "{\"v\":2}")).isFalse();
        assertThat(table.insert("keystore:password x/y#%_", "{\"v\":3}")).isTrue();

        KvRow a = table.get("a").orElseThrow();
        assertThat(mapper.readTree(a.valueJson()).get("v").asInt()).isEqualTo(1);
        assertThat(table.list()).extracting(KvRow::id).containsExactly("a", "keystore:password x/y#%_");
        assertThat(backend.stateKeys("statestore"))
                .containsExactlyInAnyOrder("configs#index", "configs:a", "configs:keystore:password x/y#%_");

        assertThat(table.replace("a", "{\"v\":4}", a.etag())).isTrue();
        assertThat(table.replace("a", "{\"v\":5}", a.etag())).isFalse();
        assertThat(table.replace("absent", "{\"v\":5}", a.etag())).isFalse();
        assertThat(table.update("a", row -> "{\"v\":6}")).isTrue();
        assertThat(table.update("a", row -> null)).isFalse();
        assertThat(table.update("absent", row -> "{}")).isFalse();
        assertThat(mapper.readTree(table.get("a").orElseThrow().valueJson()).get("v").asInt()).isEqualTo(6);

        assertThat(table.put("a", "{\"v\":7}")).isFalse();
        assertThat(table.put("b", "{\"v\":8}")).isTrue();
        assertThat(table.list()).extracting(KvRow::id).containsExactly("a", "b", "keystore:password x/y#%_");

        assertThat(table.deleteIf("a", row -> false)).isFalse();
        assertThat(table.delete("a")).isTrue();
        assertThat(table.delete("a")).isFalse();
        assertThat(table.get("a")).isEmpty();
        assertThat(table.list()).extracting(KvRow::id).containsExactly("b", "keystore:password x/y#%_");

        assertThat(table.deleteAll(row -> row.id().startsWith("k"))).isEqualTo(1);
        assertThat(table.list()).extracting(KvRow::id).containsExactly("b");
    }

    @Test
    void insertIfSeesEveryRowAndCanRefuse() {
        DaprKvTable table = new DaprKvTable(backend, "statestore", "trusted_keys");
        table.insert("k1", "{\"alias\":\"one\"}");

        assertThat(table.insertIf("k2", "{\"alias\":\"one\"}",
                rows -> rows.stream().noneMatch(r -> r.valueJson().contains("\"one\"")))).isFalse();
        assertThat(table.insertIf("k2", "{\"alias\":\"two\"}",
                rows -> rows.stream().noneMatch(r -> r.valueJson().contains("\"two\"")))).isTrue();
        assertThat(table.list()).extracting(KvRow::id).containsExactly("k1", "k2");
    }

    @Test
    void scansReadInBulkBatches() {
        DaprKvTable table = new DaprKvTable(backend, "statestore", "t");
        int rows = DaprKvTable.BULK_BATCH * 2 + 3;
        for (int i = 0; i < rows; i++) {
            table.insert(String.format("%04d", i), "{\"i\":" + i + "}");
        }
        assertThat(table.list()).hasSize(rows).first().extracting(KvRow::id).isEqualTo("0000");
        assertThat(table.deleteAll(row -> true)).isEqualTo(rows);
        assertThat(backend.stateKeys("statestore")).containsExactly("t#index");
    }

    @Test
    void tablesAreSeparateAndNamesAreChecked() {
        DaprKvTable one = new DaprKvTable(backend, "statestore", "one");
        DaprKvTable two = new DaprKvTable(backend, "statestore", "two");
        one.insert("x", "1");
        assertThat(two.get("x")).isEmpty();
        assertThat(two.list()).isEmpty();
        assertThat(one.getTable()).isEqualTo("one");
        assertThat(one.rowKey("x")).isEqualTo("one:x");
        assertThat(one.indexKey()).isEqualTo("one#index");
        for (String bad : List.of("", " ", "a:b", "a#b")) {
            assertThatThrownBy(() -> new DaprKvTable(backend, "statestore", bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void anIndexThatIsNotJsonIsAnError() {
        backend.saveState("statestore", "t#index", "\"not an object\"");
        DaprKvTable table = new DaprKvTable(backend, "statestore", "t");
        assertThat(table.list()).isEmpty();
        backend.saveState("statestore", "t#index", "{oops");
        assertThatThrownBy(table::list).isInstanceOf(DaprException.class).hasMessageContaining("t#index");
    }

    @Test
    void aRaceOnTheIndexIsRetried() {
        Interfering dapr = new Interfering(backend);
        DaprKvTable table = new DaprKvTable(dapr, "statestore", "t");
        table.insert("a", "1");
        // a concurrent insert of "b" lands between this insert's index read and its transaction
        dapr.beforeTransact = once(() -> new DaprKvTable(backend, "statestore", "t").insert("b", "2"));
        assertThat(table.insert("c", "3")).isTrue();
        assertThat(table.list()).extracting(KvRow::id).containsExactly("a", "b", "c");
        assertThat(dapr.transactions.get()).isEqualTo(3);

        // a concurrent update of "a" lands before the delete: the delete re-checks the new version
        dapr.beforeTransact = once(() -> backend.saveState("statestore", "t:a", "{\"keep\":true}"));
        assertThat(table.deleteIf("a", row -> !row.valueJson().contains("keep"))).isFalse();
        assertThat(table.get("a")).isPresent();
    }

    @Test
    void aRaceOnARowIsRetried() {
        Interfering dapr = new Interfering(backend);
        DaprKvTable table = new DaprKvTable(dapr, "statestore", "t");
        table.insert("a", "{\"n\":0}");
        AtomicInteger calls = new AtomicInteger();
        assertThat(table.update("a", row -> {
            if (calls.getAndIncrement() == 0) {
                backend.saveState("statestore", "t:a", "{\"n\":1}");
            }
            return "{\"n\":2}";
        })).isTrue();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void theIndexIsCreatedOnceUnderARace() {
        Interfering dapr = new Interfering(backend);
        dapr.beforeInsert = () -> backend.insertState("statestore", "t#index", "{\"ids\":[]}");
        DaprKvTable table = new DaprKvTable(dapr, "statestore", "t");
        assertThat(table.insert("a", "1")).isTrue();
        assertThat(table.list()).extracting(KvRow::id).containsExactly("a");
    }

    @Test
    void endlessRacesGiveUp() {
        Interfering dapr = new Interfering(backend);
        DaprKvTable table = new DaprKvTable(dapr, "statestore", "t");
        table.insert("a", "1");
        dapr.beforeTransact = () -> backend.saveState("statestore", "t#index",
                backend.getState("statestore", "t#index").orElseThrow().valueJson());
        assertThatThrownBy(() -> table.insert("b", "2")).isInstanceOf(DaprException.class)
                .hasMessageContaining("insert b");
        assertThatThrownBy(() -> table.delete("a")).isInstanceOf(DaprException.class)
                .hasMessageContaining("delete a");
        dapr.beforeTransact = null;

        dapr.beforeSave = () -> backend.saveState("statestore", "t:a", "1");
        assertThatThrownBy(() -> table.update("a", row -> "2")).isInstanceOf(DaprException.class)
                .hasMessageContaining("update a");
        dapr.beforeSave = null;

        Interfering noIndex = new Interfering(new InMemoryDaprClient());
        noIndex.beforeInsert = () -> {
            throw new DaprEtagMismatchException("lost", "ERR_STATE_SAVE");
        };
        assertThatThrownBy(() -> new DaprKvTable(noIndex, "s", "t").list()).isInstanceOf(DaprException.class)
                .hasMessageContaining("create the index");
    }

    @Test
    void putGivesUpWhenEveryAttemptLoses() {
        // the row vanishes between every update and insert attempt: the insert sees it in the index, the update
        // does not find it
        DaprClient vanishing = new Interfering(backend) {
            @Override
            public Optional<StateEntry> getState(String store, String key) {
                return key.endsWith(":a") ? Optional.empty() : super.getState(store, key);
            }
        };
        new DaprKvTable(backend, "statestore", "t").insert("a", "1");
        assertThatThrownBy(() -> new DaprKvTable(vanishing, "statestore", "t").put("a", "2"))
                .isInstanceOf(DaprException.class).hasMessageContaining("put a");
    }

    @Test
    void concurrentInsertsOfOneIdHaveOneWinner() throws Exception {
        DaprKvTable table = new DaprKvTable(backend, "statestore", "t");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                int n = i;
                tasks.add(() -> table.insert("same", "{\"n\":" + n + "}"));
                tasks.add(() -> table.insert("id-" + n, "{}"));
            }
            int winners = 0;
            for (Future<Boolean> f : pool.invokeAll(tasks)) {
                winners += f.get() ? 1 : 0;
            }
            assertThat(winners).isEqualTo(17);
            assertThat(table.list()).hasSize(17);
        } finally {
            pool.shutdownNow();
        }
    }

    private static Runnable once(Runnable hook) {
        AtomicInteger runs = new AtomicInteger();
        return () -> {
            if (runs.getAndIncrement() == 0) {
                hook.run();
            }
        };
    }

    /** Delegates to a real client and runs a hook before chosen calls, to stage races deterministically. */
    private static class Interfering implements DaprClient {
        private final DaprClient delegate;
        final AtomicInteger transactions = new AtomicInteger();
        Runnable beforeTransact;
        Runnable beforeInsert;
        Runnable beforeSave;

        Interfering(DaprClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<StateEntry> getState(String store, String key) {
            return delegate.getState(store, key);
        }

        @Override
        public void saveState(String store, String key, String valueJson) {
            delegate.saveState(store, key, valueJson);
        }

        @Override
        public void insertState(String store, String key, String valueJson) {
            run(beforeInsert);
            delegate.insertState(store, key, valueJson);
        }

        @Override
        public void saveState(String store, String key, String valueJson, String etag) {
            run(beforeSave);
            delegate.saveState(store, key, valueJson, etag);
        }

        @Override
        public List<StateEntry> getBulkState(String store, List<String> keys) {
            return delegate.getBulkState(store, keys);
        }

        @Override
        public void transact(String store, List<StateOperation> operations) {
            transactions.incrementAndGet();
            run(beforeTransact);
            delegate.transact(store, operations);
        }

        @Override
        public void deleteState(String store, String key, String etag) {
            delegate.deleteState(store, key, etag);
        }

        @Override
        public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
            return delegate.invokeBinding(binding, operation, data, metadata);
        }

        @Override
        public void publish(String pubsub, String topic, byte[] body, String contentType,
                            Map<String, String> metadata) {
            delegate.publish(pubsub, topic, body, contentType, metadata);
        }

        @Override
        public boolean isHealthy() {
            return delegate.isHealthy();
        }

        private static void run(Runnable hook) {
            if (hook != null) {
                hook.run();
            }
        }
    }
}
