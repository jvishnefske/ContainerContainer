package org.artifactory.dapr.pubsub;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprClient;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Publishes {@link CloudEvent}s to one Dapr pub/sub component. The event goes out in CloudEvents structured mode, so
 * subscribers receive exactly these attributes whichever broker the component uses (in-memory, Redis, Kafka, NATS,
 * RabbitMQ, a cloud bus). A partition key becomes Dapr's {@code partitionKey} publish metadata, which brokers with
 * partitions (Kafka, Event Hubs) use to keep one subject's events in order.
 */
public final class DaprEventPublisher {

    /** The content type that makes daprd forward a CloudEvent unchanged. */
    public static final String CLOUDEVENTS_JSON = "application/cloudevents+json";
    private static final Pattern EXTENSION_NAME = Pattern.compile("[a-z0-9]{1,20}");
    private static final Set<String> RESERVED = Set.of("id", "source", "specversion", "type", "datacontenttype",
            "dataschema", "subject", "time", "data", "data_base64");

    private final DaprClient dapr;
    private final String pubsub;
    private final ObjectMapper dataMapper;

    /**
     * @param dapr       the sidecar client
     * @param pubsub     the pub/sub component name
     * @param dataMapper serialises the events' data
     */
    public DaprEventPublisher(DaprClient dapr, String pubsub, ObjectMapper dataMapper) {
        this.dapr = Objects.requireNonNull(dapr, "dapr");
        this.pubsub = Objects.requireNonNull(pubsub, "pubsub");
        this.dataMapper = Objects.requireNonNull(dataMapper, "dataMapper");
    }

    public String getPubsub() {
        return pubsub;
    }

    /**
     * Publishes {@code event} to {@code topic}.
     *
     * @param partitionKey ordering key for partitioned brokers, or null
     * @throws org.artifactory.dapr.DaprException when the sidecar refuses or cannot be reached
     * @throws IllegalArgumentException when an extension attribute name is not a valid CloudEvents name
     */
    public void publish(String topic, CloudEvent event, String partitionKey) {
        Map<String, String> metadata = new HashMap<>();
        if (partitionKey != null && !partitionKey.isBlank()) {
            metadata.put("partitionKey", partitionKey);
        }
        dapr.publish(pubsub, topic, toJson(event), CLOUDEVENTS_JSON, metadata);
    }

    /** The structured-mode JSON document of {@code event}. */
    public byte[] toJson(CloudEvent event) {
        ObjectNode doc = dataMapper.createObjectNode();
        doc.put("specversion", "1.0");
        doc.put("id", event.id());
        doc.put("source", event.source());
        doc.put("type", event.type());
        if (event.subject() != null) {
            doc.put("subject", event.subject());
        }
        if (event.dataSchema() != null) {
            doc.put("dataschema", event.dataSchema());
        }
        event.extensions().forEach((name, value) -> {
            if (!EXTENSION_NAME.matcher(name).matches() || RESERVED.contains(name)) {
                throw new IllegalArgumentException("'" + name + "' is not a CloudEvents extension attribute name");
            }
            doc.put(name, value);
        });
        doc.put("datacontenttype", "application/json");
        doc.set("data", dataMapper.valueToTree(event.data()));
        try {
            return dataMapper.writeValueAsBytes(doc);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise a Jackson tree", e);
        }
    }
}
