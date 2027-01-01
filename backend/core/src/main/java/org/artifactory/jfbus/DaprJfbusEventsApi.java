package org.artifactory.jfbus;

import com.github.luben.zstd.Zstd;
import lombok.extern.slf4j.Slf4j;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.dapr.pubsub.RawCloudEvent;
import org.jfrog.eventing.facade.TopicId;
import org.jfrog.jfbus.client.api.EventsApi;
import org.jfrog.jfbus.client.model.EventToSend;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.artifactory.jfbus.JfbusConstants.HEADER_CONTENT_TYPE;
import static org.artifactory.jfbus.JfbusConstants.HEADER_DATA_SCHEMA;
import static org.artifactory.jfbus.JfbusConstants.HEADER_ID;
import static org.artifactory.jfbus.JfbusConstants.HEADER_SOURCE;
import static org.artifactory.jfbus.JfbusConstants.HEADER_SPEC_VERSION;
import static org.artifactory.jfbus.JfbusConstants.HEADER_SUBJECT;
import static org.artifactory.jfbus.JfbusConstants.HEADER_TIME;
import static org.artifactory.jfbus.JfbusConstants.HEADER_TYPE;

/**
 * The JFBus events API with Dapr pub/sub behind it: the one call the JFBus outbox relay makes
 * ({@link org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator} flushes through {@link #publishEvents},
 * driven by {@link DaprOutboxRelay}) publishes each event as a structured
 * CloudEvent to the pub/sub component, on topic {@code <namespace>.<name>} (the fully qualified JFBus topic name,
 * for example {@code artifactory.repo_cud}). Direct produce ({@link DaprEventingFacade#produce}) goes through the same
 * mapping, so an event looks the same on the bus whether the outbox is on or off.
 * <p>
 * Mapping. JFBus messages carry their CloudEvents attributes as headers ({@link JfbusConstants}); they become the
 * event's attributes. Every other header becomes an extension attribute when its lowercased name is a valid CloudEvents
 * extension name, and is dropped (logged at debug) otherwise. A numeric {@code time} header (epoch milliseconds, as
 * {@link JfbusEventingService} stamps it) becomes RFC 3339. A missing {@code type} falls back to the topic name, a
 * missing {@code id} to a random UUID, a missing {@code source} to {@code artifactory}. The message key is the
 * partition key. Payloads the outbox stored zstd-compressed are decompressed first.
 * <p>
 * A failed publish throws, so the outbox keeps the batch and retries it: delivery is at least once, and a retried
 * event keeps its {@code id}, which consumers use to drop duplicates. Only {@link #publishEvents} is implemented; the
 * other JFBus broker calls (consumer registration, reads, acknowledgements) do not exist on Dapr pub/sub.
 */
@Slf4j
class DaprJfbusEventsApi extends EventsApi {

    /** The outbox's payload codec property ({@code zstd} when it compressed the payload). */
    static final String CODEC_PROPERTY = "jfbus-payload-codec";
    static final String DEFAULT_SOURCE = "artifactory";

    private final DaprEventPublisher publisher;
    private final AtomicLong sequence = new AtomicLong();

    DaprJfbusEventsApi(DaprEventPublisher publisher) {
        this.publisher = publisher;
    }

    DaprEventPublisher publisher() {
        return publisher;
    }

    /**
     * Publishes {@code events} in order.
     *
     * @return one sequence number per event (Dapr pub/sub assigns no offsets)
     * @throws org.artifactory.dapr.DaprException when the sidecar refuses or cannot be reached
     */
    @Override
    public List<Long> publishEvents(String namespace, String topicName, List<EventToSend> events, Long producerId,
            String tenant) {
        String topic = new TopicId(namespace, topicName).getFullyQualifiedName();
        List<Long> offsets = new ArrayList<>(events.size());
        for (EventToSend event : events) {
            publisher.publish(topic, toCloudEvent(topic, event), event.getKey());
            offsets.add(sequence.incrementAndGet());
        }
        log.trace("Published {} JFBus events to Dapr pub/sub '{}' topic {}", events.size(), publisher.getPubsub(),
                topic);
        return offsets;
    }

    static RawCloudEvent toCloudEvent(String topic, EventToSend event) {
        Map<String, String> headers = new HashMap<>();
        if (event.getProperties() != null) {
            event.getProperties().forEach((name, value) -> {
                if (value != null) {
                    headers.put(name, String.valueOf(value));
                }
            });
        }
        headers.remove(HEADER_SPEC_VERSION);
        String id = firstNonNull(headers.remove(HEADER_ID), event.getSourceId(), UUID.randomUUID().toString());
        String source = firstNonNull(headers.remove(HEADER_SOURCE),
                event.getSource() == null ? null : event.getSource().toString(), DEFAULT_SOURCE);
        String type = firstNonNull(headers.remove(HEADER_TYPE), event.getType(), topic);
        String subject = firstNonNull(headers.remove(HEADER_SUBJECT), event.getSubject(), null);
        String contentType = firstNonNull(headers.remove(HEADER_CONTENT_TYPE), event.getContentType(), null);
        String dataSchema = firstNonNull(headers.remove(HEADER_DATA_SCHEMA), event.getSchema(), null);
        String time = firstNonNull(rfc3339(headers.remove(HEADER_TIME)),
                event.getEventTime() == null ? null : event.getEventTime().toInstant().toString(), null);
        byte[] data = payload(event.getPayload(), headers.remove(CODEC_PROPERTY));
        Map<String, String> extensions = new HashMap<>();
        headers.forEach((name, value) -> {
            String extension = name.toLowerCase(Locale.ROOT);
            if (DaprEventPublisher.isExtensionName(extension)) {
                extensions.put(extension, value);
            } else {
                log.debug("JFBus header '{}' of event {} is not a CloudEvents extension name; not forwarded", name,
                        id);
            }
        });
        return new RawCloudEvent(id, source, type, subject, dataSchema, time, contentType, data, extensions);
    }

    private static byte[] payload(Object payload, String codec) {
        byte[] bytes = switch (payload) {
            case null -> null;
            case byte[] b -> b;
            default -> String.valueOf(payload).getBytes(StandardCharsets.UTF_8);
        };
        if (bytes != null && "zstd".equals(codec)) {
            return Zstd.decompress(bytes, Math.toIntExact(Zstd.getFrameContentSize(bytes)));
        }
        return bytes;
    }

    private static String rfc3339(String time) {
        if (time != null && !time.isEmpty() && time.chars().allMatch(Character::isDigit)) {
            return Instant.ofEpochMilli(Long.parseLong(time)).toString();
        }
        return time;
    }

    private static String firstNonNull(String first, String second, String fallback) {
        if (first != null) {
            return first;
        }
        return second != null ? second : fallback;
    }
}
