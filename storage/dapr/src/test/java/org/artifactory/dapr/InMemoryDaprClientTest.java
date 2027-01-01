package org.artifactory.dapr;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D1: the in-process fake keeps the semantics spike 001 measured on daprd 1.19.3. */
class InMemoryDaprClientTest {

    private final InMemoryDaprClient dapr = new InMemoryDaprClient();

    @Test
    void etagSavesAndTransactionsFollowDaprd() {
        assertThatThrownBy(() -> dapr.saveState("s", "k", "1", "any")).isInstanceOf(DaprEtagMismatchException.class);
        dapr.saveState("s", "k", "1");
        String etag = dapr.getState("s", "k").orElseThrow().etag();
        dapr.saveState("s", "k", "2", etag);
        assertThatThrownBy(() -> dapr.saveState("s", "k", "3", etag)).isInstanceOf(DaprEtagMismatchException.class);
        assertThat(dapr.getBulkState("s", List.of("k", "nope"))).extracting(StateEntry::valueJson)
                .containsExactly("2");

        String current = dapr.getState("s", "k").orElseThrow().etag();
        for (StateOperation losing : List.of(StateOperation.upsert("k", "4", etag), StateOperation.insert("k", "4"),
                StateOperation.delete("k", etag), StateOperation.delete("absent", "x"),
                StateOperation.upsert("absent", "4", "x"))) {
            assertThatThrownBy(() -> dapr.transact("s", List.of(StateOperation.upsert("side", "1", null), losing)))
                    .isInstanceOf(DaprEtagMismatchException.class)
                    .satisfies(e -> assertThat(((DaprException) e).getErrorCode())
                            .isEqualTo(DaprClient.TRANSACTION_ERROR));
        }
        assertThat(dapr.getState("s", "side")).isEmpty();

        dapr.transact("s", List.of(StateOperation.upsert("k", "5", current), StateOperation.insert("n", "1"),
                StateOperation.delete("absent", null)));
        assertThat(dapr.getState("s", "k").orElseThrow().valueJson()).isEqualTo("5");
        dapr.transact("s", List.of(StateOperation.delete("n", dapr.getState("s", "n").orElseThrow().etag())));
        assertThat(dapr.stateKeys("s")).containsExactly("k");
    }

    @Test
    void aNarrowDoubleRefusesTheKvCallsLoudly() {
        DaprClient narrow = new DaprClient() {
            @Override
            public java.util.Optional<StateEntry> getState(String store, String key) {
                return java.util.Optional.empty();
            }

            @Override
            public void saveState(String store, String key, String valueJson) {
            }

            @Override
            public void insertState(String store, String key, String valueJson) {
            }

            @Override
            public void deleteState(String store, String key, String etag) {
            }

            @Override
            public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
                return new byte[0];
            }

            @Override
            public void publish(String pubsub, String topic, byte[] body, String contentType,
                                Map<String, String> metadata) {
            }

            @Override
            public boolean isHealthy() {
                return true;
            }
        };
        assertThatThrownBy(() -> narrow.saveState("s", "k", "1", "e"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> narrow.getBulkState("s", List.of("k")))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> narrow.transact("s", List.of()))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void stateOperationsAreWellFormed() {
        assertThatThrownBy(() -> new StateOperation(StateOperation.Kind.DELETE, "k", "1", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StateOperation(StateOperation.Kind.INSERT, "k", "1", "e"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StateOperation.upsert("k", null, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> StateOperation.delete(null, null)).isInstanceOf(NullPointerException.class);
        assertThat(StateOperation.delete("k", "e").valueJson()).isNull();
    }

    @Test
    void everyWriteGetsANewEtag() {
        dapr.saveState("s", "k", "1");
        String first = dapr.getState("s", "k").orElseThrow().etag();
        dapr.saveState("s", "k", "2");

        StateEntry second = dapr.getState("s", "k").orElseThrow();
        assertThat(second.etag()).isNotEqualTo(first);
        assertThat(second.valueJson()).isEqualTo("2");
        assertThat(dapr.stateKeys("s")).containsExactly("k");
        assertThat(dapr.getState("other", "k")).isEmpty();
    }

    @Test
    void insertOnlySucceedsOnAnAbsentKey() {
        dapr.insertState("s", "k", "1");
        assertThatThrownBy(() -> dapr.insertState("s", "k", "2")).isInstanceOf(DaprEtagMismatchException.class);
        assertThat(dapr.getState("s", "k").orElseThrow().valueJson()).isEqualTo("1");
    }

    @Test
    void deleteHonoursTheEtag() {
        dapr.saveState("s", "k", "1");
        String etag = dapr.getState("s", "k").orElseThrow().etag();

        assertThatThrownBy(() -> dapr.deleteState("s", "k", "stale")).isInstanceOf(DaprEtagMismatchException.class);
        dapr.deleteState("s", "k", etag);
        assertThat(dapr.getState("s", "k")).isEmpty();

        dapr.deleteState("s", "k", etag);
        dapr.saveState("s", "k", "1");
        dapr.deleteState("s", "k", null);
        assertThat(dapr.getState("s", "k")).isEmpty();
    }

    @Test
    void bindingsStoreCopiesAndFailLikeLocalstorage() {
        byte[] data = {1, 2, 3};
        dapr.invokeBinding("b", "create", data, Map.of("fileName", "o"));
        data[0] = 9;

        assertThat(dapr.invokeBinding("b", "get", null, Map.of("fileName", "o"))).containsExactly(1, 2, 3);
        assertThat(dapr.bindingObjects("b")).containsExactly("o");
        dapr.invokeBinding("b", "create", null, Map.of("fileName", "empty"));
        assertThat(dapr.invokeBinding("b", "get", null, Map.of("fileName", "empty"))).isEmpty();
        assertThat(dapr.invokeBinding("b", "delete", null, Map.of("fileName", "o"))).isEmpty();

        assertThatThrownBy(() -> dapr.invokeBinding("b", "get", null, Map.of("fileName", "o")))
                .isInstanceOf(DaprException.class).hasMessageContaining("file not found");
        assertThatThrownBy(() -> dapr.invokeBinding("b", "delete", null, Map.of("fileName", "o")))
                .isInstanceOf(DaprException.class);
        assertThatThrownBy(() -> dapr.invokeBinding("b", "list", null, Map.of()))
                .isInstanceOf(DaprException.class).hasMessageContaining("does not support");
        assertThatThrownBy(() -> dapr.invokeBinding("b", "create", data, Map.of()))
                .isInstanceOf(DaprException.class).hasMessageContaining("needs metadata fileName");
    }

    @Test
    void theObjectNameMetadataIsConfigurable() {
        InMemoryDaprClient s3 = new InMemoryDaprClient("key");
        s3.invokeBinding("b", "create", new byte[] {1}, Map.of("key", "o"));
        assertThat(s3.bindingObjects("b")).containsExactly("o");
    }

    @Test
    void publishRecordsAndDeliversToSubscribersOfThatTopicOnly() {
        List<String> got = new ArrayList<>();
        dapr.subscribe("pubsub", "a", m -> got.add(m.bodyAsString()));

        dapr.publish("pubsub", "a", "one".getBytes(), "text/plain", Map.of("k", "v"));
        dapr.publish("pubsub", "b", "two".getBytes(), "text/plain", Map.of());

        assertThat(got).containsExactly("one");
        assertThat(dapr.published()).extracting(InMemoryDaprClient.Message::topic).containsExactly("a", "b");
        assertThat(dapr.published().getFirst().metadata()).containsEntry("k", "v");
    }

    @Test
    void healthIsSettable() {
        assertThat(dapr.isHealthy()).isTrue();
        dapr.setHealthy(false);
        assertThat(dapr.isHealthy()).isFalse();
    }

    @Test
    void stateEntriesRejectNulls() {
        assertThatThrownBy(() -> new StateEntry("k", null, "e")).isInstanceOf(NullPointerException.class);
    }
}
