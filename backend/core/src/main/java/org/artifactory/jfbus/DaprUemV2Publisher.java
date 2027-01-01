package org.artifactory.jfbus;

import lombok.extern.slf4j.Slf4j;
import org.artifactory.dapr.pubsub.CloudEvent;
import org.artifactory.dapr.pubsub.DaprEventPublisher;

import java.util.UUID;

import static org.jfrog.common.ExceptionLogUtils.debugOrError;

/**
 * UEM v2 over Dapr pub/sub ({@code artifactory.uemv2.publisher.transport=dapr}): each event goes to the pub/sub
 * component as a structured CloudEvent on topic {@code artifactory.mb_<entityType>}, the fully qualified name the
 * JFBus path uses, so consumers see the same topics and CloudEvents attributes whichever transport is on. The
 * partition key is the request's override, else its subject (one entity's events stay in order on partitioned
 * brokers). Event headers become CloudEvents extension attributes; transport headers are JFBus-specific and are not
 * forwarded.
 * <p>
 * Fire-and-forget like {@link UemV2PublisherImpl}: a sidecar or broker failure is logged through
 * {@code debugOrError} and never reaches the caller. Topics need no registration: Dapr pub/sub components create
 * them on first publish where the broker allows it, else the broker's administrator does.
 */
@Slf4j
class DaprUemV2Publisher implements UemV2Publisher {

    static final String TOPIC_PREFIX = "artifactory.mb_";

    private final DaprEventPublisher publisher;

    DaprUemV2Publisher(DaprEventPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public void publish(UemV2PublishRequest request) {
        try {
            String id = request.id() != null ? request.id() : UUID.randomUUID().toString();
            String partitionKey = request.partitionKeyOverride() != null ? request.partitionKeyOverride()
                    : request.subject();
            publisher.publish(TOPIC_PREFIX + request.entityType(), new CloudEvent(id, request.source(),
                    request.type(), request.subject(), request.dataSchema(), request.data(), request.eventHeaders()),
                    partitionKey);
        } catch (Exception e) {
            debugOrError(log, "UEM v2 Dapr publish failed: type='" + request.type() + "' subject='"
                    + request.subject() + "' pubsub='" + publisher.getPubsub() + "'", e);
        }
    }

    @Override
    public void createTopic(String entityType, int partitions) {
        log.debug("UEM v2 over Dapr: topic {}{} is created by the pub/sub component or the broker", TOPIC_PREFIX,
                entityType);
    }
}
