package org.artifactory.dapr.queue;

import com.fasterxml.jackson.databind.JsonNode;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.app.DaprAppChannel.BulkEntry;
import org.artifactory.dapr.app.DaprAppChannel.BulkHandler;
import org.artifactory.dapr.app.DaprAppChannel.DeliveryStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * A persistent queue (S5) as a bulk pub/sub subscription: the broker keeps the queue, Dapr delivers it in batches, and
 * this consumer does what {@code PersistentQueueImpl} does over its DB cursor:
 * <ol>
 *     <li>decodes each entry's CloudEvent data into a queue event; an entry that does not decode is dropped (a poison
 *     message never gets better by redelivery);</li>
 *     <li>skips entries already processed: pub/sub is at-least-once, so a redelivered CloudEvent id that has a done
 *     marker ({@code queue-<name>-done-<id>}, expiring after {@code doneTtl}) is acknowledged without work;</li>
 *     <li>reduces the batch with the queue's reduction behaviour (for example the existing
 *     {@code EliminateEventBehavior} and {@code SimilarPathDedupBehavior}, which have exactly this shape);</li>
 *     <li>hands the reduced batch to the processor; success acknowledges every entry of the batch and writes their
 *     done markers, a failure asks for redelivery of all of them (Dapr resiliency policies set the backoff).</li>
 * </ol>
 * Order holds only within a partition of the broker (a Kafka partition key, for example the repository key), as with
 * any pub/sub; the DB cursor gave a total order. Processors must tolerate a batch arriving twice when the process dies
 * between processing and writing the markers.
 *
 * @param <E> the queue's event type
 */
public final class DedupingQueueConsumer<E> implements BulkHandler {

    private static final Logger log = LoggerFactory.getLogger(DedupingQueueConsumer.class);

    private final DaprClient client;
    private final String store;
    private final String queue;
    private final Function<JsonNode, E> decoder;
    private final UnaryOperator<List<E>> reduction;
    private final Consumer<List<E>> processor;
    private final Duration doneTtl;

    /**
     * @param store     the state store that keeps the done markers
     * @param queue     the queue's name (part of the marker keys)
     * @param decoder   the CloudEvent's {@code data} to an event; throwing drops the entry
     * @param reduction the batch dedupe; {@link UnaryOperator#identity()} for none
     * @param processor does the work for a reduced batch; throwing asks for redelivery
     * @param doneTtl   how long a done marker outlives its event (longer than the broker's redelivery horizon)
     */
    public DedupingQueueConsumer(DaprClient client, String store, String queue, Function<JsonNode, E> decoder,
            UnaryOperator<List<E>> reduction, Consumer<List<E>> processor, Duration doneTtl) {
        this.client = Objects.requireNonNull(client, "client");
        this.store = Objects.requireNonNull(store, "store");
        this.queue = Objects.requireNonNull(queue, "queue");
        this.decoder = Objects.requireNonNull(decoder, "decoder");
        this.reduction = Objects.requireNonNull(reduction, "reduction");
        this.processor = Objects.requireNonNull(processor, "processor");
        this.doneTtl = Objects.requireNonNull(doneTtl, "doneTtl");
    }

    @Override
    public Map<String, DeliveryStatus> onBatch(List<BulkEntry> entries) {
        Map<String, DeliveryStatus> statuses = new LinkedHashMap<>();
        List<E> events = new ArrayList<>();
        Map<String, String> pendingIds = new LinkedHashMap<>();
        for (BulkEntry entry : entries) {
            String eventId = entry.event().path("id").asText("");
            if (!eventId.isEmpty() && client.getState(store, doneKey(eventId)).isPresent()) {
                statuses.put(entry.entryId(), DeliveryStatus.SUCCESS);
                continue;
            }
            E event;
            try {
                event = decoder.apply(entry.event().path("data"));
            } catch (RuntimeException e) {
                log.warn("Queue {}: dropping event {} that does not decode: {}", queue, eventId, e.getMessage());
                statuses.put(entry.entryId(), DeliveryStatus.DROP);
                continue;
            }
            events.add(event);
            pendingIds.put(entry.entryId(), eventId);
        }
        if (pendingIds.isEmpty()) {
            return statuses;
        }
        List<E> reduced = reduction.apply(events);
        try {
            if (reduced != null && !reduced.isEmpty()) {
                processor.accept(reduced);
            }
        } catch (RuntimeException e) {
            log.warn("Queue {}: batch of {} events failed, asking for redelivery: {}", queue, pendingIds.size(),
                    e.getMessage(), e);
            pendingIds.keySet().forEach(id -> statuses.put(id, DeliveryStatus.RETRY));
            return statuses;
        }
        pendingIds.forEach((entryId, eventId) -> {
            if (!eventId.isEmpty()) {
                client.saveState(store, doneKey(eventId), "true", null, doneTtl);
            }
            statuses.put(entryId, DeliveryStatus.SUCCESS);
        });
        log.debug("Queue {}: processed {} events reduced to {}", queue, pendingIds.size(),
                reduced == null ? 0 : reduced.size());
        return statuses;
    }

    private String doneKey(String eventId) {
        return "queue-" + queue + "-done-" + eventId;
    }
}
