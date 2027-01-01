package org.artifactory.jfbus;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.common.ConstantValues;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.artifactory.unifiedevent.constants.SupportedUnifiedEvents;
import org.artifactory.unifiedevent.dispatchers.UemV2EventDispatcher;
import org.artifactory.unifiedevent.model.EventEnvelope;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/** D4: UEM v2 events reach the Dapr pub/sub component as CloudEvents on the JFBus topic names. */
class DaprUemV2PublisherTest extends ArtifactoryHomeBoundJUnitTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryDaprClient dapr = new InMemoryDaprClient();
    private final DaprUemV2Publisher publisher =
            new DaprUemV2Publisher(new DaprEventPublisher(dapr, "pubsub", mapper));

    @Test
    void aRequestBecomesACloudEventOnTheEntityTopicKeyedBySubject() throws Exception {
        publisher.publish(UemV2PublishRequest.builder()
                .id("evt-1")
                .source("artifactory//node-1")
                .type("artifactory.repository.created")
                .subject("repos/my-repo")
                .dataSchema("https://schema.example.com/v1")
                .entityType("repository")
                .data(Map.of("repoKey", "my-repo"))
                .eventHeader("tenant", "t1")
                .transportHeader("x-jfbus-only", "dropped")
                .build());

        InMemoryDaprClient.Message message = dapr.published().getFirst();
        assertThat(message.pubsub()).isEqualTo("pubsub");
        assertThat(message.topic()).isEqualTo("artifactory.mb_repository");
        assertThat(message.contentType()).isEqualTo("application/cloudevents+json");
        assertThat(message.metadata()).containsExactlyEntriesOf(Map.of("partitionKey", "repos/my-repo"));
        JsonNode event = mapper.readTree(message.body());
        assertThat(event.get("id").asText()).isEqualTo("evt-1");
        assertThat(event.get("source").asText()).isEqualTo("artifactory//node-1");
        assertThat(event.get("type").asText()).isEqualTo("artifactory.repository.created");
        assertThat(event.get("subject").asText()).isEqualTo("repos/my-repo");
        assertThat(event.get("dataschema").asText()).isEqualTo("https://schema.example.com/v1");
        assertThat(event.get("tenant").asText()).isEqualTo("t1");
        assertThat(event.has("x-jfbus-only")).isFalse();
        assertThat(event.get("data").get("repoKey").asText()).isEqualTo("my-repo");
    }

    @Test
    void aMissingIdIsGeneratedAndThePartitionOverrideWins() throws Exception {
        publisher.publish(request().partitionKeyOverride("p-7").build());
        publisher.publish(request().partitionKeyOverride("p-7").build());

        assertThat(dapr.published()).hasSize(2);
        assertThat(dapr.published()).allSatisfy(m -> assertThat(m.metadata()).containsEntry("partitionKey", "p-7"));
        String first = mapper.readTree(dapr.published().get(0).body()).get("id").asText();
        String second = mapper.readTree(dapr.published().get(1).body()).get("id").asText();
        assertThat(first).isNotBlank().isNotEqualTo(second);
    }

    @Test
    void sidecarAndMappingFailuresAreSwallowed() {
        DaprClient down = mock(DaprClient.class);
        doThrow(new DaprException("sidecar unreachable", null)).when(down)
                .publish(anyString(), anyString(), any(), anyString(), anyMap());
        DaprUemV2Publisher unreachable = new DaprUemV2Publisher(new DaprEventPublisher(down, "pubsub", mapper));

        assertThatCode(() -> {
            unreachable.publish(request().build());
            publisher.publish(request().eventHeader("Not-Valid", "x").build());
            publisher.createTopic("repository", 3);
        }).doesNotThrowAnyException();
        assertThat(dapr.published()).isEmpty();
    }

    @Test
    void theUemV2DispatcherPublishesARepositoryEventThroughDapr() throws Exception {
        getOrCreateArtifactoryHomeStub().setProperty(ConstantValues.uemV2PublisherEnabled, "true");
        UemV2EventDispatcher dispatcher = new UemV2EventDispatcher(publisher, new UemV2AsyncPublisher(publisher));
        EventEnvelope<Object> envelope = EventEnvelope.<Object>builder()
                .specVersion("1.0")
                .id("evt-9")
                .type(SupportedUnifiedEvents.AFTER_REPO_CREATE)
                .source("artifactory://svc@node1")
                .time("2027-01-01T12:00:00Z")
                .subject("repos/libs-release")
                .dataSchema("afterRepoCreate")
                .dataContentType("application/json")
                .data(Map.of("key", "libs-release"))
                .build();

        assertThat(dispatcher.isEnabled()).isTrue();
        dispatcher.onContextCreated();
        assertThat(dispatcher.dispatchEvent(envelope).shouldProceed()).isTrue();

        InMemoryDaprClient.Message message = dapr.published().getFirst();
        assertThat(message.topic()).isEqualTo("artifactory.mb_repository");
        JsonNode event = mapper.readTree(message.body());
        assertThat(event.get("id").asText()).isEqualTo("evt-9");
        assertThat(event.get("type").asText()).isEqualTo(SupportedUnifiedEvents.AFTER_REPO_CREATE.getType());
        assertThat(event.get("data").get("key").asText()).isEqualTo("libs-release");
    }

    private static UemV2PublishRequest.UemV2PublishRequestBuilder request() {
        return UemV2PublishRequest.builder()
                .source("artifactory//node-1")
                .type("artifactory.repository.created")
                .subject("repos/my-repo")
                .dataSchema("https://schema.example.com/v1")
                .entityType("repository")
                .data(Map.of("repoKey", "my-repo"));
    }
}
