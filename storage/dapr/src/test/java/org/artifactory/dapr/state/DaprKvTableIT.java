package org.artifactory.dapr.state;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.Daprd;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.StateEntry;
import org.artifactory.dapr.StateOperation;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S7 against a real daprd 1.19.3 with state.sqlite: the semantics the KV table relies on, then the table. */
class DaprKvTableIT {

    private static Daprd daprd;
    private static HttpDaprClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeAll
    static void start() throws Exception {
        daprd = Daprd.start(0);
        client = new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(10));
    }

    @AfterAll
    static void stop() throws Exception {
        if (daprd != null) {
            daprd.close();
        }
    }

    @Test
    void etagSavesBulkReadsAndTransactionsBehaveAsTheFake() {
        assertThatThrownBy(() -> client.saveState("statestore", "it7-absent", "1", "any"))
                .isInstanceOf(DaprEtagMismatchException.class);
        client.saveState("statestore", "it7-a", "{\"v\":1}");
        String etag = client.getState("statestore", "it7-a").orElseThrow().etag();
        client.saveState("statestore", "it7-a", "{\"v\":2}", etag);
        assertThatThrownBy(() -> client.saveState("statestore", "it7-a", "{\"v\":3}", etag))
                .isInstanceOf(DaprEtagMismatchException.class);

        List<StateEntry> bulk = client.getBulkState("statestore", List.of("it7-a", "it7-nope"));
        assertThat(bulk).extracting(StateEntry::key).containsExactly("it7-a");
        assertThat(bulk.getFirst().valueJson()).isEqualTo("{\"v\":2}");

        String current = client.getState("statestore", "it7-a").orElseThrow().etag();
        client.transact("statestore", List.of(StateOperation.upsert("it7-a", "{\"v\":4}", current),
                StateOperation.insert("it7-b", "{\"v\":1}")));
        for (List<StateOperation> losing : List.of(
                List.of(StateOperation.upsert("it7-c", "1", null), StateOperation.upsert("it7-a", "5", current)),
                List.of(StateOperation.upsert("it7-c", "1", null), StateOperation.insert("it7-b", "2")),
                List.of(StateOperation.upsert("it7-c", "1", null), StateOperation.delete("it7-b", "stale")),
                List.of(StateOperation.upsert("it7-c", "1", null), StateOperation.delete("it7-absent", "x")))) {
            assertThatThrownBy(() -> client.transact("statestore", losing))
                    .isInstanceOf(DaprEtagMismatchException.class);
        }
        assertThat(client.getState("statestore", "it7-c")).isEmpty();
        assertThat(client.getState("statestore", "it7-a").orElseThrow().valueJson()).isEqualTo("{\"v\":4}");
    }

    @Test
    void theTableKeepsRowsAndIndexConsistent() throws Exception {
        DaprKvTable table = new DaprKvTable(client, "statestore", "it-configs");
        assertThat(table.insert("keystore:password x/y#%_", "{\"v\":1}")).isTrue();
        assertThat(table.insert("keystore:password x/y#%_", "{\"v\":2}")).isFalse();
        assertThat(table.put("b", "{\"v\":3}")).isTrue();
        assertThat(table.put("b", "{\"v\":4}")).isFalse();
        KvRow b = table.get("b").orElseThrow();
        assertThat(mapper.readTree(b.valueJson()).get("v").asInt()).isEqualTo(4);
        assertThat(table.replace("b", "{\"v\":5}", b.etag())).isTrue();
        assertThat(table.replace("b", "{\"v\":6}", b.etag())).isFalse();
        assertThat(table.list()).extracting(KvRow::id).containsExactly("b", "keystore:password x/y#%_");

        assertThat(table.delete("b")).isTrue();
        assertThat(table.delete("b")).isFalse();
        assertThat(table.list()).extracting(KvRow::id).containsExactly("keystore:password x/y#%_");
    }

    @Test
    void concurrentInsertsThroughTheSidecarHaveOneWinnerPerId() throws Exception {
        DaprKvTable table = new DaprKvTable(client, "statestore", "it-race");
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                int n = i;
                tasks.add(() -> table.insert("same", "{\"n\":" + n + "}"));
                tasks.add(() -> table.insert("id-" + n, "{}"));
            }
            int winners = 0;
            for (Future<Boolean> f : pool.invokeAll(tasks)) {
                winners += f.get() ? 1 : 0;
            }
            assertThat(winners).isEqualTo(7);
            assertThat(table.list()).hasSize(7);
        } finally {
            pool.shutdownNow();
        }
    }
}
