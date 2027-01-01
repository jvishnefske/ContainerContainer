package org.artifactory.jfbus;

import lombok.extern.slf4j.Slf4j;
import org.jfrog.eventing.admin.TopicInfo;
import org.jfrog.eventing.consume.EventConsumer;
import org.jfrog.eventing.consume.EventConsumerOptions;
import org.jfrog.eventing.facade.Cancellable;
import org.jfrog.eventing.facade.ConsumeOptions;
import org.jfrog.eventing.facade.EventingFacade;
import org.jfrog.eventing.facade.Message;
import org.jfrog.eventing.facade.MessageBatch;
import org.jfrog.eventing.facade.PublishOptions;
import org.jfrog.eventing.facade.TopicCreationOptions;
import org.jfrog.eventing.facade.TopicId;
import org.jfrog.eventing.jfbus.outbox.mapper.MessageToEventRecordConverter;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator;
import org.jfrog.eventing.produce.DefaultOutgoingEvent;
import org.jfrog.eventing.produce.EventProducer;
import org.jfrog.eventing.produce.EventProducerOptions;
import org.jfrog.eventing.produce.OutgoingEvent;
import org.jfrog.jfbus.client.model.EventToSend;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The {@link EventingFacade} of the Dapr JFBus transport ({@code artifactory.jfbus.transport=dapr}), so
 * {@link JfbusEventingService} and everything above it (UEM v1, repo CUD, federation, metadata events) publish to
 * Dapr pub/sub unchanged.
 * <ul>
 *     <li>{@link #produceViaOutbox}: the JFBus outbox stays the delivery guarantee. Messages go into the same JDBC
 *     outbox table through JFrog's {@link OutboxOperator}, in the caller's database transaction, and
 *     {@link DaprOutboxRelay} flushes the table to pub/sub through {@link DaprJfbusEventsApi}.</li>
 *     <li>{@link #produce}: publishes at once through the same mapping (outbox off).</li>
 *     <li>Topics need no administration: pub/sub components create them on first publish where the broker allows
 *     it, else the broker's administrator does. {@link #createTopic} and {@link #findTopic} report the topic as it
 *     was asked for.</li>
 *     <li>Consuming is not supported over Dapr yet (it needs a subscription endpoint or a streaming subscription):
 *     {@link #consume} and the typed producer/consumer API throw {@link UnsupportedOperationException}.</li>
 * </ul>
 */
@Slf4j
class DaprEventingFacade implements EventingFacade {

    static final String BROKER_TECHNOLOGY = "dapr";

    private final DaprJfbusEventsApi eventsApi;
    private final Supplier<OutboxOperator> outbox;

    /**
     * @param eventsApi the Dapr-backed events API
     * @param outbox    the outbox operator, or a supplier of null when the outbox is off
     */
    DaprEventingFacade(DaprJfbusEventsApi eventsApi, Supplier<OutboxOperator> outbox) {
        this.eventsApi = eventsApi;
        this.outbox = outbox;
    }

    @Override
    public void produce(List<Message> messages, TopicId topicId, PublishOptions options) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        List<EventToSend> events = wrap(messages).stream()
                .map(MessageToEventRecordConverter::toEventToSend)
                .toList();
        eventsApi.publishEvents(topicId.getNamespace(), topicId.getName(), events, null, null);
    }

    @Override
    public void produceViaOutbox(List<Message> messages, TopicId topicId, String tenant) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        OutboxOperator operator = outbox.get();
        if (operator == null) {
            throw new IllegalStateException("The JFBus outbox is off (artifactory.jfbus.use.outbox.enabled=false): "
                    + "use produce");
        }
        operator.write(tenant, topicId.getName(), topicId.getNamespace(), wrap(messages));
        log.trace("Saved {} messages to the outbox for topic {}", messages.size(), topicId.getFullyQualifiedName());
    }

    private static List<OutgoingEvent<Message, String>> wrap(List<Message> messages) {
        return messages.stream()
                .<OutgoingEvent<Message, String>>map(m -> new DefaultOutgoingEvent<Message, String>()
                        .setValue(m).setKey(m.getKey()))
                .toList();
    }

    @Override
    public Cancellable consume(TopicId topicId, String subscriptionKey, ConsumeOptions options,
            Consumer<MessageBatch> batchHandler) {
        throw unsupported("consuming " + topicId.getFullyQualifiedName());
    }

    @Override
    public TopicInfo createTopic(TopicId topicId, TopicCreationOptions options) {
        log.debug("JFBus over Dapr: topic {} is created by the pub/sub component or the broker",
                topicId.getFullyQualifiedName());
        return topicInfo(topicId, options == null || options.getPartitions() == null ? 1 : options.getPartitions());
    }

    @Override
    public boolean deleteTopic(TopicId topicId) {
        return false;
    }

    @Override
    public boolean topicExists(TopicId topicId) {
        return true;
    }

    @Override
    public TopicInfo findTopic(TopicId topicId) {
        return topicInfo(topicId, 1);
    }

    @Override
    public boolean removeSubscription(String topic, String subscription) {
        return false;
    }

    @Override
    public void checkHealth() {
        if (!eventsApi.publisher().isHealthy()) {
            throw new IllegalStateException("The Dapr sidecar is not healthy");
        }
    }

    @Override
    public <T, K> EventProducer<T, K> newProducer(String namespace, String topic, Class<T> valueType,
            Class<K> keyType, Function<T, K> keyExtractor, EventProducerOptions options, boolean createTopic) {
        throw unsupported("typed producers");
    }

    @Override
    public <T, K> EventConsumer<T, K> newConsumer(String namespace, Set<String> topics, boolean pattern,
            String subscription, Class<T> valueType, Class<K> keyType, EventConsumerOptions options,
            boolean createTopic) {
        throw unsupported("consumers");
    }

    @Override
    public String getClientId() {
        return "artifactory-dapr-" + eventsApi.publisher().getPubsub();
    }

    @Override
    public String getBrokerTechnology() {
        return BROKER_TECHNOLOGY;
    }

    private static TopicInfo topicInfo(TopicId topicId, int partitions) {
        return new TopicInfo() {
            @Override
            public String getNamespace() {
                return topicId.getNamespace();
            }

            @Override
            public String getTopicName() {
                return topicId.getName();
            }

            @Override
            public int getNumPartitions() {
                return partitions;
            }
        };
    }

    private static UnsupportedOperationException unsupported(String what) {
        return new UnsupportedOperationException("JFBus over Dapr (artifactory.jfbus.transport=dapr) does not support "
                + what + " yet; only publishing is supported");
    }
}
