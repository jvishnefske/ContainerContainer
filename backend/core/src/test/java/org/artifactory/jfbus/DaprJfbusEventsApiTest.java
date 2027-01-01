package org.artifactory.jfbus;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.luben.zstd.Zstd;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.dapr.pubsub.RawCloudEvent;
import org.jfrog.jfbus.client.model.EventToSend;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** S3: JFBus events map onto structured CloudEvents on the fully qualified JFBus topic. */
class DaprJfbusEventsApiTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private static EventToSend event(Map<String, Object> properties, Object payload) {
        EventToSend event = new EventToSend();
        event.setProperties(new HashMap<>(properties));
        event.setPayload(payload);
        event.setKey("repos/libs-release");
        return event;
    }

    private static Map<String, Object> uemV1Headers() {
        Map<String, Object> headers = new HashMap<>();
        headers.put(JfbusConstants.HEADER_SPEC_VERSION, "1.0");
        headers.put(JfbusConstants.HEADER_ID, "e-1");
        headers.put(JfbusConstants.HEADER_TYPE, "artifactory.repository.created");
        headers.put(JfbusConstants.HEADER_SOURCE, "artifactory://jfrt@node-1");
        headers.put(JfbusConstants.HEADER_TIME, "2027-01-01T00:00:00Z");
        headers.put(JfbusConstants.HEADER_SUBJECT, "repos/libs-release");
        headers.put(JfbusConstants.HEADER_CONTENT_TYPE, "application/json");
        headers.put(JfbusConstants.HEADER_DATA_SCHEMA, "https://schema.example/v1");
        headers.put(JfbusConstants.HEADER_PROJECT, "p1");
        headers.put(JfbusConstants.HEADER_VIRTUAL_FEDERATED, true);
        headers.put("x-not-an-extension", "dropped");
        headers.put("nullvalue", null);
        return headers;
    }

    @Test
    void publishesEachEventOnTheFullyQualifiedTopicKeyedByTheMessageKey() throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprJfbusEventsApi api = new DaprJfbusEventsApi(new DaprEventPublisher(dapr, "events", mapper));

        List<Long> offsets = api.publishEvents("artifactory", "repo_cud", List.of(
                event(uemV1Headers(), "{\"repoKey\":\"libs-release\"}".getBytes(StandardCharsets.UTF_8)),
                event(uemV1Headers(), "{}".getBytes(StandardCharsets.UTF_8))), 7L, null);

        assertThat(offsets).containsExactly(1L, 2L);
        assertThat(dapr.published()).hasSize(2);
        InMemoryDaprClient.Message message = dapr.published().getFirst();
        assertThat(message.pubsub()).isEqualTo("events");
        assertThat(message.topic()).isEqualTo("artifactory.repo_cud");
        assertThat(message.contentType()).isEqualTo(DaprEventPublisher.CLOUDEVENTS_JSON);
        assertThat(message.metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "repos/libs-release"));
        JsonNode doc = mapper.readTree(message.body());
        assertThat(doc.get("id").asText()).isEqualTo("e-1");
        assertThat(doc.get("type").asText()).isEqualTo("artifactory.repository.created");
        assertThat(doc.get("source").asText()).isEqualTo("artifactory://jfrt@node-1");
        assertThat(doc.get("time").asText()).isEqualTo("2027-01-01T00:00:00Z");
        assertThat(doc.get("subject").asText()).isEqualTo("repos/libs-release");
        assertThat(doc.get("dataschema").asText()).isEqualTo("https://schema.example/v1");
        assertThat(doc.get("project").asText()).isEqualTo("p1");
        assertThat(doc.get("virtualfederated").asText()).isEqualTo("true");
        assertThat(doc.has("x-not-an-extension")).isFalse();
        assertThat(doc.has("nullvalue")).isFalse();
        assertThat(doc.get("data")).isEqualTo(mapper.readTree("{\"repoKey\":\"libs-release\"}"));
    }

    @Test
    void epochMillisTimeBecomesRfc3339() {
        Map<String, Object> headers = uemV1Headers();
        headers.put(JfbusConstants.HEADER_TIME, "1798761600000");

        RawCloudEvent event = DaprJfbusEventsApi.toCloudEvent("t", event(headers, null));

        assertThat(event.time()).isEqualTo("2027-01-01T00:00:00Z");
        assertThat(event.data()).isNull();
    }

    @Test
    void missingHeadersFallBackToTheEventFieldsThenToDefaults() {
        EventToSend fields = event(Map.of(), "text");
        fields.setSourceId("id-from-field");
        fields.setSource(URI.create("artifactory://field"));
        fields.setType("type.from.field");
        fields.setSubject("subject-from-field");
        fields.setContentType("text/plain");
        fields.setSchema("schema-from-field");
        fields.setEventTime(OffsetDateTime.of(2027, 1, 1, 6, 0, 0, 0, ZoneOffset.ofHours(6)));

        RawCloudEvent fromFields = DaprJfbusEventsApi.toCloudEvent("artifactory.topic", fields);

        assertThat(fromFields.id()).isEqualTo("id-from-field");
        assertThat(fromFields.source()).isEqualTo("artifactory://field");
        assertThat(fromFields.type()).isEqualTo("type.from.field");
        assertThat(fromFields.subject()).isEqualTo("subject-from-field");
        assertThat(fromFields.dataContentType()).isEqualTo("text/plain");
        assertThat(fromFields.dataSchema()).isEqualTo("schema-from-field");
        assertThat(fromFields.time()).isEqualTo("2027-01-01T00:00:00Z");
        assertThat(fromFields.data()).isEqualTo("text".getBytes(StandardCharsets.UTF_8));

        EventToSend bare = new EventToSend();
        RawCloudEvent defaults = DaprJfbusEventsApi.toCloudEvent("artifactory.topic", bare);
        assertThat(defaults.id()).isNotBlank();
        assertThat(defaults.source()).isEqualTo(DaprJfbusEventsApi.DEFAULT_SOURCE);
        assertThat(defaults.type()).isEqualTo("artifactory.topic");
        assertThat(defaults.subject()).isNull();
        assertThat(defaults.time()).isNull();
        assertThat(defaults.extensions()).isEmpty();
    }

    @Test
    void zstdPayloadsFromTheOutboxAreDecompressed() {
        byte[] json = "{\"repoKey\":\"libs-release\",\"padding\":\"aaaaaaaaaaaaaaaaaaaaaaaa\"}"
                .getBytes(StandardCharsets.UTF_8);
        Map<String, Object> headers = uemV1Headers();
        headers.put(DaprJfbusEventsApi.CODEC_PROPERTY, "zstd");

        RawCloudEvent event = DaprJfbusEventsApi.toCloudEvent("t", event(headers, Zstd.compress(json)));

        assertThat(event.data()).isEqualTo(json);
        assertThat(event.extensions()).doesNotContainKey(DaprJfbusEventsApi.CODEC_PROPERTY);
    }
}
