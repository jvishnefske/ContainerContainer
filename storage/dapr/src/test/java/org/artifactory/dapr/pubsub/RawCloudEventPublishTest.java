package org.artifactory.dapr.pubsub;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D3 (S3): events with already-serialised data go out as structured CloudEvents, JSON data inline. */
class RawCloudEventPublishTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private static RawCloudEvent event(String contentType, String data) {
        return new RawCloudEvent("e-1", "artifactory://jfrt@node-1", "artifactory.repository.created",
                "repos/libs-release", "https://schema.example/v1", "2027-01-01T00:00:00Z", contentType,
                data == null ? null : data.getBytes(StandardCharsets.UTF_8), Map.of("project", "p1"));
    }

    @Test
    void jsonDataTravelsInlineOverRealHttp() throws Exception {
        try (FakeDaprdServer daprd = new FakeDaprdServer(new InMemoryDaprClient())) {
            DaprEventPublisher publisher = new DaprEventPublisher(
                    new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(5)), "pubsub", mapper);

            publisher.publish("artifactory.repo_cud", event("application/json", "{\"repoKey\":\"libs\"}"), "k1");

            InMemoryDaprClient.Message message = daprd.backend().published().getFirst();
            assertThat(message.topic()).isEqualTo("artifactory.repo_cud");
            assertThat(message.contentType()).isEqualTo(DaprEventPublisher.CLOUDEVENTS_JSON);
            assertThat(message.metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "k1"));
            JsonNode doc = mapper.readTree(message.body());
            assertThat(doc.get("specversion").asText()).isEqualTo("1.0");
            assertThat(doc.get("id").asText()).isEqualTo("e-1");
            assertThat(doc.get("source").asText()).isEqualTo("artifactory://jfrt@node-1");
            assertThat(doc.get("type").asText()).isEqualTo("artifactory.repository.created");
            assertThat(doc.get("subject").asText()).isEqualTo("repos/libs-release");
            assertThat(doc.get("dataschema").asText()).isEqualTo("https://schema.example/v1");
            assertThat(doc.get("time").asText()).isEqualTo("2027-01-01T00:00:00Z");
            assertThat(doc.get("datacontenttype").asText()).isEqualTo("application/json");
            assertThat(doc.get("project").asText()).isEqualTo("p1");
            assertThat(doc.get("data")).isEqualTo(mapper.readTree("{\"repoKey\":\"libs\"}"));
            assertThat(doc.has("data_base64")).isFalse();
        }
    }

    @Test
    void jsonSuffixTypesWithParametersAreJson() throws Exception {
        JsonNode doc = mapper.readTree(new DaprEventPublisher(new InMemoryDaprClient(), "p", mapper)
                .toJson(event("application/vnd.jfrog+json; charset=utf-8", "[1,2]")));
        assertThat(doc.get("data")).isEqualTo(mapper.readTree("[1,2]"));
    }

    @Test
    void nonJsonOrUnparsableDataTravelsAsBase64() throws Exception {
        DaprEventPublisher publisher = new DaprEventPublisher(new InMemoryDaprClient(), "p", mapper);
        for (RawCloudEvent e : new RawCloudEvent[] {event("application/octet-stream", "{\"a\":1}"),
                event("application/json", "not json"), event("application/json", "1 trailing"),
                event("application/json", "")}) {
            JsonNode doc = mapper.readTree(publisher.toJson(e));
            assertThat(doc.has("data")).as(e.toString()).isFalse();
            assertThat(Base64.getDecoder().decode(doc.get("data_base64").asText())).isEqualTo(e.data());
        }
    }

    @Test
    void optionalAttributesAreOmittedAndTheContentTypeDefaultsToOctetStream() throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprEventPublisher publisher = new DaprEventPublisher(dapr, "p", mapper);

        publisher.publish("t", new RawCloudEvent("e", "s", "x", null, null, null, null, null, null), null);

        JsonNode doc = mapper.readTree(dapr.published().getFirst().body());
        assertThat(doc.get("datacontenttype").asText()).isEqualTo("application/octet-stream");
        for (String absent : new String[] {"subject", "dataschema", "time", "data", "data_base64"}) {
            assertThat(doc.has(absent)).as(absent).isFalse();
        }
        assertThat(dapr.published().getFirst().metadata()).isEmpty();
        assertThat(publisher.isHealthy()).isTrue();
        dapr.setHealthy(false);
        assertThat(publisher.isHealthy()).isFalse();
    }

    @Test
    void extensionNamesAreChecked() {
        assertThat(DaprEventPublisher.isExtensionName("packagetype")).isTrue();
        for (String name : new String[] {null, "virtualFederated", "with-dash", "id", "data_base64",
                "averyveryverylongname1", ""}) {
            assertThat(DaprEventPublisher.isExtensionName(name)).as(String.valueOf(name)).isFalse();
        }
        DaprEventPublisher publisher = new DaprEventPublisher(new InMemoryDaprClient(), "p", mapper);
        assertThatThrownBy(() -> publisher.toJson(new RawCloudEvent("e", "s", "x", null, null, null, null, null,
                Map.of("Bad", "v")))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Bad");
    }

    @Test
    void valueSemanticsCompareTheDataBytes() {
        RawCloudEvent a = event("application/json", "{}");
        RawCloudEvent b = event("application/json", "{}");
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b).isNotEqualTo(event("application/json", "[]"))
                .isNotEqualTo("x");
        assertThat(a.toString()).contains("e-1").contains("2 bytes").doesNotContain("{}");
        assertThat(new RawCloudEvent("e", "s", "x", null, null, null, null, null, null).toString())
                .contains("data=null");
        assertThatThrownBy(() -> new RawCloudEvent("e", null, "x", null, null, null, null, null, null))
                .isInstanceOf(NullPointerException.class);
    }
}
