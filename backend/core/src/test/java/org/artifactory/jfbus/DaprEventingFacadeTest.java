package org.artifactory.jfbus;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.jfrog.eventing.admin.TopicInfo;
import org.jfrog.eventing.facade.Message;
import org.jfrog.eventing.facade.TopicCreationOptions;
import org.jfrog.eventing.facade.TopicId;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S3: the facade publishes, reports topics as asked and refuses what Dapr pub/sub cannot do yet. */
class DaprEventingFacadeTest {

    private final InMemoryDaprClient dapr = new InMemoryDaprClient();
    private final AtomicBoolean outboxAsked = new AtomicBoolean();
    private final DaprEventingFacade facade = new DaprEventingFacade(
            new DaprJfbusEventsApi(new DaprEventPublisher(dapr, "events", new ObjectMapper())), () -> {
                outboxAsked.set(true);
                return (OutboxOperator) null;
            });
    private final TopicId topic = new TopicId("artifactory", "uem_v1");

    @Test
    void produceMapsTheMessageHeadersAndKey() throws Exception {
        facade.produce(List.of(Message.builder().key("k").headers(Map.of("id", "e-1", "type", "t"))
                .payload(new byte[] {1, 2}).build()), topic);

        assertThat(dapr.published()).hasSize(1);
        assertThat(dapr.published().getFirst().topic()).isEqualTo("artifactory.uem_v1");
        assertThat(dapr.published().getFirst().metadata()).containsEntry("partitionKey", "k");
        assertThat(dapr.published().getFirst().bodyAsString()).contains("\"id\":\"e-1\"").contains("data_base64");
    }

    @Test
    void emptyBatchesDoNothing() throws Exception {
        facade.produce(List.of(), topic);
        facade.produce(null, topic);
        facade.produceViaOutbox(List.of(), topic, null);
        facade.produceViaOutbox(null, topic, null);

        assertThat(dapr.published()).isEmpty();
        assertThat(outboxAsked).isFalse();
    }

    @Test
    void topicsNeedNoAdministration() {
        TopicInfo created = facade.createTopic(topic, TopicCreationOptions.builder().partitions(8).build());
        assertThat(created.getNamespace()).isEqualTo("artifactory");
        assertThat(created.getTopicName()).isEqualTo("uem_v1");
        assertThat(created.getNumPartitions()).isEqualTo(8);
        assertThat(facade.createTopic(topic, (TopicCreationOptions) null).getNumPartitions()).isEqualTo(1);
        assertThat(facade.createTopic(topic, TopicCreationOptions.builder().build()).getNumPartitions()).isEqualTo(1);
        assertThat(facade.findTopic(topic).getTopicName()).isEqualTo("uem_v1");
        assertThat(facade.topicExists(topic)).isTrue();
        assertThat(facade.deleteTopic(topic)).isFalse();
        assertThat(facade.removeSubscription("t", "s")).isFalse();
        assertThat(facade.getBrokerTechnology()).isEqualTo("dapr");
        assertThat(facade.getClientId()).isEqualTo("artifactory-dapr-events");
    }

    @Test
    void healthFollowsTheSidecar() {
        facade.checkHealth();
        dapr.setHealthy(false);
        assertThatThrownBy(facade::checkHealth).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void consumingIsNotSupportedYet() {
        assertThatThrownBy(() -> facade.consume(topic, "s", null, batch -> { }))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("artifactory.uem_v1");
        assertThatThrownBy(() -> facade.newProducer("n", "t", String.class, String.class, s -> s, null, false))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> facade.newConsumer("n", java.util.Set.of("t"), false, "s", String.class,
                String.class, null, false)).isInstanceOf(UnsupportedOperationException.class);
    }
}
