package org.artifactory.event.relay;

import org.artifactory.dapr.pubsub.CloudEvent;
import org.artifactory.dapr.relay.OutboxEvent;
import org.artifactory.dapr.relay.OutboxSource;
import org.artifactory.storage.StorageException;
import org.artifactory.storage.db.event.dao.StorageEventsDao;
import org.artifactory.storage.event.StorageEventInfo;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The storage event table ({@code storage_events}, binaries that may have lost their last reference) as an outbox.
 * The relay reads the rows straight from {@link StorageEventsDao}, without the GC consumer's
 * {@code gc.eventsCleanup.delayMillis} filter; the GC consumer deletes rows only after that delay (20 minutes by
 * default), so a relay running every few seconds sees each row before it is gone. Ids come from a sequence taken at
 * insert time, so the relay's settle time covers transactions that commit out of id order.
 * <p>
 * The table only holds GC work not yet consumed, so there is no backlog worth skipping: {@link #latestId()} is 0 and a
 * new relay starts with whatever rows are still pending.
 * <p>
 * Each row becomes a CloudEvent on topic {@value #TOPIC}: id {@code storage_events-<eventId>}, type
 * {@code artifactory.storage.<delete|...>}, subject {@code sha1/<sha1>}, extension {@code sequence} the event id,
 * partition key the SHA-1.
 */
public final class StorageEventsOutboxSource implements OutboxSource {

    public static final String TOPIC = "artifactory.storage_events";
    static final String TYPE_PREFIX = "artifactory.storage.";

    private final StorageEventsDao dao;
    private final String source;

    public StorageEventsOutboxSource(StorageEventsDao dao, String source) {
        this.dao = Objects.requireNonNull(dao, "dao");
        this.source = Objects.requireNonNull(source, "source");
    }

    @Override
    public List<OutboxEvent> after(long cursor, int limit) {
        try {
            return dao.loadEventsByParams(cursor, limit).stream().map(this::toOutboxEvent).toList();
        } catch (SQLException e) {
            throw new StorageException("Failed to read storage events after " + cursor, e);
        }
    }

    @Override
    public long latestId() {
        return 0;
    }

    OutboxEvent toOutboxEvent(StorageEventInfo info) {
        String type = info.type().name();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", info.eventId());
        data.put("timestamp", info.timestamp());
        data.put("type", type);
        data.put("sha1", info.sha1());
        data.put("sha256", info.sha256());
        data.put("size", info.size());
        data.put("retryCount", info.getRetryCount());
        CloudEvent event = new CloudEvent("storage_events-" + info.eventId(), source, TYPE_PREFIX + type,
                "sha1/" + info.sha1(), null, data, Map.of("sequence", Long.toString(info.eventId())));
        return new OutboxEvent(info.eventId(), info.timestamp(), TOPIC, event, info.sha1());
    }
}
