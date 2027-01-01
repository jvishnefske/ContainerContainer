package org.artifactory.event.relay;

import org.artifactory.dapr.pubsub.CloudEvent;
import org.artifactory.dapr.relay.OutboxEvent;
import org.artifactory.dapr.relay.OutboxSource;
import org.artifactory.repo.event.EventInfo;
import org.artifactory.storage.event.EventsService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * The node event log ({@code node_events}) as an outbox. Rows reach {@code node_events} only through the shift from
 * {@code node_events_tmp}, which runs under a cluster lock and hands out sequential ids in its own transaction, so a
 * row with a smaller id never commits after a larger one: the relay reads exactly what the log's cursor consumers
 * read, through the same {@link EventsService}.
 * <p>
 * Each row becomes a CloudEvent on topic {@value #TOPIC}: id {@code node_events-<eventId>}, type
 * {@code artifactory.node.<create|update|delete|props|...>}, subject the node path, extension {@code sequence} the
 * event id, partition key the repository key (one repository's events stay in order on partitioned brokers).
 */
public final class NodeEventsOutboxSource implements OutboxSource {

    public static final String TOPIC = "artifactory.node_events";
    static final String TYPE_PREFIX = "artifactory.node.";

    private final EventsService events;
    private final String source;

    public NodeEventsOutboxSource(EventsService events, String source) {
        this.events = Objects.requireNonNull(events, "events");
        this.source = Objects.requireNonNull(source, "source");
    }

    @Override
    public List<OutboxEvent> after(long cursor, int limit) {
        return events.getEventsAfter(cursor, null, null, limit, "").stream().map(this::toOutboxEvent).toList();
    }

    @Override
    public long latestId() {
        return events.getLastEventLogId();
    }

    OutboxEvent toOutboxEvent(EventInfo info) {
        String path = info.getPath();
        int slash = path.indexOf('/');
        String repoKey = slash < 0 ? path : path.substring(0, slash);
        String type = info.getType().name();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", info.getEventId());
        data.put("timestamp", info.getTimestamp());
        data.put("type", type);
        data.put("path", path);
        data.put("repoKey", repoKey);
        data.put("hints", info.getHints() == null ? List.of() : List.copyOf(new TreeSet<>(info.getHints())));
        CloudEvent event = new CloudEvent("node_events-" + info.getEventId(), source, TYPE_PREFIX + type, path, null,
                data, Map.of("sequence", Long.toString(info.getEventId())));
        return new OutboxEvent(info.getEventId(), info.getTimestamp(), TOPIC, event, repoKey);
    }
}
