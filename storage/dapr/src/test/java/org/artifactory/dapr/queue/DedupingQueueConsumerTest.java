package org.artifactory.dapr.queue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.ManualClock;
import org.artifactory.dapr.app.DaprAppChannel.BulkEntry;
import org.artifactory.dapr.app.DaprAppChannel.DeliveryStatus;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

/** S5.1: a persistent queue as a bulk subscription: redeliveries dedupe, batches reduce, failures redeliver. */
class DedupingQueueConsumerTest {

    private static final Duration DONE_TTL = Duration.ofHours(1);

    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryDaprClient dapr = new InMemoryDaprClient();
    private final List<List<String>> processed = new CopyOnWriteArrayList<>();

    /** Keeps the last event per path, like the queue's SimilarPathDedupBehavior. */
    private static final UnaryOperator<List<String>> LAST_PER_PATH = events -> {
        Map<String, String> byPath = new LinkedHashMap<>();
        for (String e : events) {
            byPath.remove(e.split(":")[1]);
            byPath.put(e.split(":")[1], e);
        }
        return new ArrayList<>(byPath.values());
    };

    @Test
    void reducesTheBatchProcessesItOnceAndAcknowledgesEveryEntry() {
        DedupingQueueConsumer<String> consumer = consumer(LAST_PER_PATH, processed::add);

        Map<String, DeliveryStatus> statuses = consumer.onBatch(List.of(
                entry("a", "1", "create:/libs/x"), entry("b", "2", "update:/libs/x"), entry("c", "3", "create:/y")));

        assertThat(processed).containsExactly(List.of("update:/libs/x", "create:/y"));
        assertThat(statuses).containsExactly(Map.entry("a", DeliveryStatus.SUCCESS),
                Map.entry("b", DeliveryStatus.SUCCESS), Map.entry("c", DeliveryStatus.SUCCESS));
        assertThat(dapr.stateKeys("statestore")).containsExactlyInAnyOrder("queue-index-done-1",
                "queue-index-done-2", "queue-index-done-3");
    }

    @Test
    void aRedeliveredEventIsAcknowledgedWithoutWork() {
        DedupingQueueConsumer<String> consumer = consumer(UnaryOperator.identity(), processed::add);
        consumer.onBatch(List.of(entry("a", "1", "create:/x")));

        Map<String, DeliveryStatus> statuses = consumer.onBatch(List.of(entry("z", "1", "create:/x")));

        assertThat(statuses).containsExactly(Map.entry("z", DeliveryStatus.SUCCESS));
        assertThat(processed).hasSize(1);
    }

    @Test
    void doneMarkersExpire() {
        ManualClock clock = new ManualClock();
        dapr.setClock(clock);
        DedupingQueueConsumer<String> consumer = consumer(UnaryOperator.identity(), processed::add);
        consumer.onBatch(List.of(entry("a", "1", "create:/x")));

        clock.advance(DONE_TTL);
        consumer.onBatch(List.of(entry("a", "1", "create:/x")));

        assertThat(processed).hasSize(2);
    }

    @Test
    void aFailingBatchIsRetriedAsAWholeAndWritesNoMarkers() {
        DedupingQueueConsumer<String> consumer = consumer(UnaryOperator.identity(), batch -> {
            throw new IllegalStateException("index down");
        });

        Map<String, DeliveryStatus> statuses = consumer.onBatch(List.of(
                entry("a", "1", "create:/x"), entry("b", "2", "create:/y")));

        assertThat(statuses).containsOnly(Map.entry("a", DeliveryStatus.RETRY), Map.entry("b", DeliveryStatus.RETRY));
        assertThat(dapr.stateKeys("statestore")).isEmpty();
    }

    @Test
    void anUndecodableEventIsDroppedAndTheRestProceed() {
        DedupingQueueConsumer<String> consumer = consumer(UnaryOperator.identity(), processed::add);

        Map<String, DeliveryStatus> statuses = consumer.onBatch(List.of(
                entry("a", "1", "garbage"), entry("b", "2", "create:/y")));

        assertThat(statuses).containsExactly(Map.entry("a", DeliveryStatus.DROP),
                Map.entry("b", DeliveryStatus.SUCCESS));
        assertThat(processed).containsExactly(List.of("create:/y"));
    }

    @Test
    void aBatchThatReducesToNothingIsAcknowledgedWithoutCallingTheProcessor() {
        DedupingQueueConsumer<String> eliminating = consumer(events -> List.of(), processed::add);
        DedupingQueueConsumer<String> nulling = consumer(events -> null, processed::add);

        assertThat(eliminating.onBatch(List.of(entry("a", "1", "create:/x"))))
                .containsExactly(Map.entry("a", DeliveryStatus.SUCCESS));
        assertThat(nulling.onBatch(List.of(entry("b", "2", "delete:/x"))))
                .containsExactly(Map.entry("b", DeliveryStatus.SUCCESS));
        assertThat(processed).isEmpty();
    }

    @Test
    void anEventWithoutAnIdIsProcessedButCannotBeDeduped() {
        DedupingQueueConsumer<String> consumer = consumer(UnaryOperator.identity(), processed::add);
        BulkEntry noId = new BulkEntry("a", mapper.createObjectNode().put("data", "create:/x"));

        consumer.onBatch(List.of(noId));
        consumer.onBatch(List.of(noId));

        assertThat(processed).hasSize(2);
        assertThat(dapr.stateKeys("statestore")).isEmpty();
        assertThat(consumer.onBatch(List.of())).isEmpty();
    }

    private DedupingQueueConsumer<String> consumer(UnaryOperator<List<String>> reduction,
            java.util.function.Consumer<List<String>> processor) {
        return new DedupingQueueConsumer<>(dapr, "statestore", "index", DedupingQueueConsumerTest::decode, reduction,
                processor, DONE_TTL);
    }

    private static String decode(JsonNode data) {
        String text = data.asText();
        if (!text.contains(":")) {
            throw new IllegalArgumentException("not an event: " + text);
        }
        return text;
    }

    private BulkEntry entry(String entryId, String eventId, String data) {
        return new BulkEntry(entryId, mapper.createObjectNode().put("id", eventId).put("data", data));
    }
}
