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
    void theObjectNameMetadataIsConfigurableAndObjectStoresDeleteAbsentObjectsQuietly() {
        InMemoryDaprClient s3 = new InMemoryDaprClient("key");
        s3.invokeBinding("b", "create", new byte[] {1}, Map.of("key", "o"));
        assertThat(s3.bindingObjects("b")).containsExactly("o");
        s3.invokeBinding("b", "delete", null, Map.of("key", "absent"));
        assertThat(s3.bindingObjects("b")).containsExactly("o");
    }

    @Test
    void listAnswersLikeLocalstorageOrLikeAnObjectStore() {
        dapr.invokeBinding("b", "create", new byte[] {1}, Map.of("fileName", "x/2"));
        dapr.invokeBinding("b", "create", new byte[] {1}, Map.of("fileName", "1"));
        assertThat(new String(dapr.invokeBindingJson("b", "list", "{\"prefix\":\"zzz\"}", Map.of())))
                .isEqualTo("[\"/in-memory/b/1\",\"/in-memory/b/x/2\"]");
        assertThat(new String(dapr.invokeBindingJson("none", "list", null, Map.of()))).isEqualTo("[]");
        assertThatThrownBy(() -> dapr.invokeBindingJson("b", "query", "{}", Map.of()))
                .isInstanceOf(DaprException.class).hasMessageContaining("does not support JSON operation query");

        InMemoryDaprClient s3 = new InMemoryDaprClient("key");
        s3.invokeBinding("b", "create", new byte[] {1, 2}, Map.of("key", "p/1"));
        assertThat(new String(s3.invokeBindingJson("b", "list", "{\"prefix\":\"p/\"}", Map.of())))
                .isEqualTo("{\"Contents\":[{\"Key\":\"p/1\",\"Size\":2}],\"IsTruncated\":false,\"NextMarker\":null}");
        assertThatThrownBy(() -> s3.invokeBindingJson("b", "list", "{bad", Map.of()))
                .isInstanceOf(DaprException.class).hasMessageContaining("not JSON");
    }

    @Test
    void replaceNeedsTheCurrentEtag() {
        dapr.saveState("s", "k", "1");
        String etag = dapr.getState("s", "k").orElseThrow().etag();
        dapr.saveState("s", "k", "2", etag, null);
        assertThat(dapr.getState("s", "k").orElseThrow().valueJson()).isEqualTo("2");
        assertThatThrownBy(() -> dapr.saveState("s", "k", "3", etag, null))
                .isInstanceOf(DaprEtagMismatchException.class);
        assertThatThrownBy(() -> dapr.saveState("s", "absent", "3", etag, null))
                .isInstanceOf(DaprEtagMismatchException.class);
    }

    @Test
    void insertConflictsCanAnswerLikePostgresql() {
        dapr.setInsertConflictAsError(true);
        dapr.insertState("s", "k", "1");
        assertThatThrownBy(() -> dapr.insertState("s", "k", "2"))
                .isInstanceOf(DaprException.class).isNotInstanceOf(DaprEtagMismatchException.class)
                .hasMessageContaining("no item was updated");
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
