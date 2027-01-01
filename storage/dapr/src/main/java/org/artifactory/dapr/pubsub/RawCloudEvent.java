package org.artifactory.dapr.pubsub;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/**
 * A CloudEvents 1.0 event whose data is already serialised: the bytes go out unchanged, as {@code data} when the
 * content type is JSON and the bytes are a JSON document, else as {@code data_base64}. Sent to Dapr in structured
 * mode like {@link CloudEvent}.
 *
 * @param id              event id; unique per source
 * @param source          the producer
 * @param type            event type
 * @param subject         what the event is about, or null
 * @param dataSchema      URI of the data's schema, or null
 * @param time            RFC 3339 timestamp, or null
 * @param dataContentType media type of {@code data}, or null for {@code application/octet-stream}
 * @param data            the payload, or null
 * @param extensions      extension attributes (names of 1 to 20 lowercase letters or digits)
 */
public record RawCloudEvent(String id, String source, String type, String subject, String dataSchema, String time,
                            String dataContentType, byte[] data, Map<String, String> extensions) {

    public RawCloudEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(type, "type");
        extensions = extensions == null ? Map.of() : Map.copyOf(extensions);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RawCloudEvent e && id.equals(e.id) && source.equals(e.source) && type.equals(e.type)
                && Objects.equals(subject, e.subject) && Objects.equals(dataSchema, e.dataSchema)
                && Objects.equals(time, e.time) && Objects.equals(dataContentType, e.dataContentType)
                && Arrays.equals(data, e.data) && extensions.equals(e.extensions);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(id, source, type, subject, dataSchema, time, dataContentType, extensions)
                + Arrays.hashCode(data);
    }

    @Override
    public String toString() {
        return "RawCloudEvent[id=" + id + ", source=" + source + ", type=" + type + ", subject=" + subject
                + ", dataContentType=" + dataContentType + ", data=" + (data == null ? "null" : data.length + " bytes")
                + ", extensions=" + extensions + "]";
    }
}
