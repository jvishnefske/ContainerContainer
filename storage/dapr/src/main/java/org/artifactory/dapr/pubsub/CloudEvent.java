package org.artifactory.dapr.pubsub;

import java.util.Map;
import java.util.Objects;

/**
 * A CloudEvents 1.0 event, sent to Dapr in structured mode ({@code application/cloudevents+json}) so the sidecar
 * forwards it as is instead of wrapping it in an envelope of its own.
 *
 * @param id         event id; unique per source
 * @param source     the producer, for example {@code artifactory//node-1}
 * @param type       event type, for example {@code artifactory.repository.created}
 * @param subject    what the event is about, for example {@code repos/libs-release}
 * @param dataSchema URI of the data's schema, or null
 * @param data       the payload, serialised as JSON
 * @param extensions extension attributes (names of 1 to 20 lowercase letters or digits, as CloudEvents requires)
 */
public record CloudEvent(String id, String source, String type, String subject, String dataSchema, Object data,
                         Map<String, String> extensions) {

    public CloudEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(type, "type");
        extensions = extensions == null ? Map.of() : Map.copyOf(extensions);
    }
}
