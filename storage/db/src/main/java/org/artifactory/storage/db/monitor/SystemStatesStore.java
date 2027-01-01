package org.artifactory.storage.db.monitor;

import java.sql.SQLException;
import java.util.List;

/**
 * Storage of the {@code system_states} table (operational states keyed by use case and id). {@link SystemStatesDao}
 * (JDBC) is the default; {@code org.artifactory.storage.db.dapr.DaprSystemStatesStore} keeps the same records in a
 * Dapr state store when {@code artifactory.systemStates.store=dapr} (docs/dapr-migration.md, S7).
 */
public interface SystemStatesStore {

    /** Inserts or replaces the record {@code (useCaseName, id)}. */
    void upsert(String useCaseName, String id, long timestamp, String nodeId, String actor, String data)
            throws SQLException;

    /** The records of the use case with a timestamp strictly after {@code sinceTimestamp} (epoch ms). */
    List<SystemStateRecord> findByUseCaseSince(String useCaseName, long sinceTimestamp) throws SQLException;

    int deleteByUseCaseAndId(String useCaseName, String id) throws SQLException;

    /** Deletes the records of the use case with a timestamp strictly before {@code cutoffMs} (epoch ms). */
    int deleteByUseCaseOlderThan(String useCaseName, long cutoffMs) throws SQLException;
}
