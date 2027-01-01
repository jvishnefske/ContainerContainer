package org.artifactory.dapr.relay;

import java.util.List;

/**
 * Reads committed rows of one outbox table (for example {@code node_events}) in event id order. The table stays the
 * source of truth: the relay only reads it, and the table's own consumers keep their cursors.
 */
public interface OutboxSource {

    /**
     * Up to {@code limit} events with an id greater than {@code cursor}, in ascending id order.
     */
    List<OutboxEvent> after(long cursor, int limit);

    /**
     * The id of the newest committed row (0 when the table is empty). A relay that starts from the latest event
     * begins after it.
     */
    long latestId();
}
