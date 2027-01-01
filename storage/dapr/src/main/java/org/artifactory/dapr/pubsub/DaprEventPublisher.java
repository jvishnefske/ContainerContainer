package org.artifactory.dapr.pubsub;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprClient;

import java.io.IOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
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
        dapr.publish(pubsub, topic, toJson(event), CLOUDEVENTS_JSON, metadata(partitionKey));
    }

    /**
     * Publishes {@code event}, whose data is already serialised, to {@code topic}.
     *
     * @param partitionKey ordering key for partitioned brokers, or null
     * @throws org.artifactory.dapr.DaprException when the sidecar refuses or cannot be reached
     * @throws IllegalArgumentException when an extension attribute name is not a valid CloudEvents name
     */
    public void publish(String topic, RawCloudEvent event, String partitionKey) {
        dapr.publish(pubsub, topic, toJson(event), CLOUDEVENTS_JSON, metadata(partitionKey));
    }

    /** True when the sidecar answers and its components are initialised. */
    public boolean isHealthy() {
        return dapr.isHealthy();
    }

    /** True when {@code name} may be a CloudEvents extension attribute: 1 to 20 lowercase letters or digits. */
    public static boolean isExtensionName(String name) {
        return name != null && EXTENSION_NAME.matcher(name).matches() && !RESERVED.contains(name);
    }

    /** The structured-mode JSON document of {@code event}. */
    public byte[] toJson(CloudEvent event) {
        ObjectNode doc = attributes(event.id(), event.source(), event.type(), event.subject(), event.dataSchema(),
                null, event.extensions());
        doc.put("datacontenttype", "application/json");
        doc.set("data", dataMapper.valueToTree(event.data()));
        return write(doc);
    }

    /**
     * The structured-mode JSON document of {@code event}: its data as {@code data} when the content type is JSON
     * ({@code application/json} or a {@code +json} type) and the bytes parse as JSON, else as {@code data_base64}.
     */
    public byte[] toJson(RawCloudEvent event) {
        ObjectNode doc = attributes(event.id(), event.source(), event.type(), event.subject(), event.dataSchema(),
                event.time(), event.extensions());
        String contentType = event.dataContentType() == null ? "application/octet-stream" : event.dataContentType();
        doc.put("datacontenttype", contentType);
        if (event.data() != null) {
            JsonNode json = isJson(contentType) ? parseOrNull(event.data()) : null;
            if (json != null) {
                doc.set("data", json);
            } else {
                doc.put("data_base64", Base64.getEncoder().encodeToString(event.data()));
            }
        }
        return write(doc);
    }

    private ObjectNode attributes(String id, String source, String type, String subject, String dataSchema,
            String time, Map<String, String> extensions) {
        ObjectNode doc = dataMapper.createObjectNode();
        doc.put("specversion", "1.0");
        doc.put("id", id);
        doc.put("source", source);
        doc.put("type", type);
        if (subject != null) {
            doc.put("subject", subject);
        }
        if (dataSchema != null) {
            doc.put("dataschema", dataSchema);
        }
        if (time != null) {
            doc.put("time", time);
        }
        extensions.forEach((name, value) -> {
            if (!isExtensionName(name)) {
                throw new IllegalArgumentException("'" + name + "' is not a CloudEvents extension attribute name");
            }
            doc.put(name, value);
        });
        return doc;
    }

    private static Map<String, String> metadata(String partitionKey) {
        Map<String, String> metadata = new HashMap<>();
        if (partitionKey != null && !partitionKey.isBlank()) {
            metadata.put("partitionKey", partitionKey);
        }
        return metadata;
    }

    private static boolean isJson(String contentType) {
        String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return mediaType.equals("application/json") || mediaType.endsWith("+json");
    }

    private JsonNode parseOrNull(byte[] data) {
        try {
            JsonNode json = dataMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(data);
            return json == null || json.isMissingNode() ? null : json;
        } catch (IOException e) {
            return null;
        }
    }

    private byte[] write(ObjectNode doc) {
        try {
            return dataMapper.writeValueAsBytes(doc);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise a Jackson tree", e);
        }
    }
}
