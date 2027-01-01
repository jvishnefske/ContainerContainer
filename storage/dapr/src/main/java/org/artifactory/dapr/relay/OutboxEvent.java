package org.artifactory.dapr.relay;

import org.artifactory.dapr.pubsub.CloudEvent;

import java.util.Objects;

/**
 * One committed row of an outbox table, ready to publish.
 *
 * @param id           the row's event id; the relay's cursor advances to it once the event is published
 * @param timestamp    when the row was written (epoch millis); rows younger than the relay's settle time wait
 * @param topic        the pub/sub topic
 * @param event        the CloudEvent to publish
 * @param partitionKey ordering key for partitioned brokers, or null
 */
public record OutboxEvent(long id, long timestamp, String topic, CloudEvent event, String partitionKey) {

    public OutboxEvent {
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(event, "event");
    }
}
