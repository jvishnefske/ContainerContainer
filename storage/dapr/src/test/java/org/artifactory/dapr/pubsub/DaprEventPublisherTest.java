package org.artifactory.dapr.pubsub;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D3: events go to the pub/sub component as structured CloudEvents 1.0. */
class DaprEventPublisherTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void publishesAStructuredCloudEventWithThePartitionKeyAsMetadata() throws Exception {
        try (FakeDaprdServer daprd = new FakeDaprdServer(new InMemoryDaprClient())) {
            DaprEventPublisher publisher = new DaprEventPublisher(
                    new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(5)), "pubsub", mapper);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("repoKey", "libs-release");
            data.put("count", 3);

            publisher.publish("artifactory.mb_repository", new CloudEvent("e-1", "artifactory//node-1",
                    "artifactory.repository.created", "repos/libs-release", "https://schema.example/v1", data,
                    Map.of("tenant", "t1")), "repos/libs-release");

            InMemoryDaprClient.Message message = daprd.backend().published().getFirst();
            assertThat(message.pubsub()).isEqualTo(publisher.getPubsub());
            assertThat(message.topic()).isEqualTo("artifactory.mb_repository");
            assertThat(message.contentType()).isEqualTo("application/cloudevents+json");
            assertThat(message.metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "repos/libs-release"));
            JsonNode event = mapper.readTree(message.body());
            assertThat(event.get("specversion").asText()).isEqualTo("1.0");
            assertThat(event.get("id").asText()).isEqualTo("e-1");
            assertThat(event.get("source").asText()).isEqualTo("artifactory//node-1");
            assertThat(event.get("type").asText()).isEqualTo("artifactory.repository.created");
            assertThat(event.get("subject").asText()).isEqualTo("repos/libs-release");
            assertThat(event.get("dataschema").asText()).isEqualTo("https://schema.example/v1");
            assertThat(event.get("datacontenttype").asText()).isEqualTo("application/json");
            assertThat(event.get("tenant").asText()).isEqualTo("t1");
            assertThat(event.get("data")).isEqualTo(mapper.readTree("{\"repoKey\":\"libs-release\",\"count\":3}"));
        }
    }

    @Test
    void optionalAttributesAreOmittedAndABlankPartitionKeyIsNoMetadata() throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprEventPublisher publisher = new DaprEventPublisher(dapr, "pubsub", mapper);

        publisher.publish("t", new CloudEvent("e", "s", "x", null, null, null, null), " ");

        JsonNode event = mapper.readTree(dapr.published().getFirst().body());
        assertThat(event.has("subject")).isFalse();
        assertThat(event.has("dataschema")).isFalse();
        assertThat(event.get("data").isNull()).isTrue();
        assertThat(dapr.published().getFirst().metadata()).isEmpty();
        publisher.publish("t", new CloudEvent("e", "s", "x", null, null, null, Map.of()), null);
        assertThat(dapr.published()).hasSize(2);
    }

    @Test
    void invalidExtensionNamesAreRefused() {
        DaprEventPublisher publisher = new DaprEventPublisher(new InMemoryDaprClient(), "pubsub", mapper);

        for (String name : new String[] {"Upper", "with-dash", "id", "averyveryverylongname1"}) {
            assertThatThrownBy(() -> publisher.toJson(new CloudEvent("e", "s", "x", null, null, null,
                    Map.of(name, "v")))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(name);
        }
    }

    @Test
    void requiredAttributesAreRequired() {
        assertThatThrownBy(() -> new CloudEvent(null, "s", "x", null, null, null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new DaprEventPublisher(new InMemoryDaprClient(), null, mapper))
                .isInstanceOf(NullPointerException.class);
    }
}
