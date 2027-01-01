package org.artifactory.storage.db.dapr;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.state.DaprKvTable;
import org.artifactory.dapr.state.KvRow;
import org.artifactory.storage.db.monitor.SystemStateRecord;
import org.artifactory.storage.db.monitor.SystemStatesStore;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * The {@code system_states} table on a Dapr state store, selected with {@code artifactory.systemStates.store=dapr}.
 * Each use case is its own {@link DaprKvTable} ({@code system_states.<url-encoded use case>}), so the per-use-case
 * scans ({@link #findByUseCaseSince}, {@link #deleteByUseCaseOlderThan}) read only that use case's rows. A row is
 * {@code {"timestamp":..,"nodeId":..,"actor":..,"data":..}}; results match
 * {@link org.artifactory.storage.db.monitor.SystemStatesDao}.
 */
public class DaprSystemStatesStore implements SystemStatesStore {

    /** The table name prefix in the state store. */
    public static final String TABLE_PREFIX = "system_states.";

    private final DaprClient client;
    private final String store;
    private final ObjectMapper mapper = new ObjectMapper();

    public DaprSystemStatesStore(DaprClient client, String store) {
        this.client = client;
        this.store = store;
    }

    /** The table of one use case; URL encoding keeps {@code :} and {@code #} out of the table name. */
    DaprKvTable table(String useCaseName) {
        return new DaprKvTable(client, store, TABLE_PREFIX + URLEncoder.encode(useCaseName, StandardCharsets.UTF_8));
    }

    @Override
    public void upsert(String useCaseName, String id, long timestamp, String nodeId, String actor, String data)
            throws SQLException {
        if (nodeId == null) {
            // node_id is NOT NULL in every dialect's system_states
            throw new SQLException("system state " + useCaseName + "/" + id + ": node id is required", "23502");
        }
        ObjectNode row = mapper.createObjectNode();
        row.put("timestamp", timestamp);
        row.put("nodeId", nodeId);
        row.put("actor", actor);
        row.put("data", data);
        DaprSql.call("upsert system state " + useCaseName + "/" + id,
                () -> table(useCaseName).put(id, row.toString()));
    }

    @Override
    public List<SystemStateRecord> findByUseCaseSince(String useCaseName, long sinceTimestamp) throws SQLException {
        return DaprSql.call("read system states " + useCaseName, () -> {
            List<SystemStateRecord> records = new ArrayList<>();
            for (KvRow row : table(useCaseName).list()) {
                SystemStateRecord record = record(useCaseName, row);
                if (record.timestamp() > sinceTimestamp) {
                    records.add(record);
                }
            }
            return records;
        });
    }

    @Override
    public int deleteByUseCaseAndId(String useCaseName, String id) throws SQLException {
        return DaprSql.call("delete system state " + useCaseName + "/" + id,
                () -> table(useCaseName).delete(id)) ? 1 : 0;
    }

    @Override
    public int deleteByUseCaseOlderThan(String useCaseName, long cutoffMs) throws SQLException {
        return DaprSql.call("delete system states " + useCaseName, () -> table(useCaseName)
                .deleteAll(row -> record(useCaseName, row).timestamp() < cutoffMs));
    }

    private SystemStateRecord record(String useCaseName, KvRow row) {
        JsonNode node;
        try {
            node = mapper.readTree(row.valueJson());
        } catch (JsonProcessingException e) {
            throw new DaprException("system state " + row.id() + " is not JSON: " + e.getOriginalMessage(), e);
        }
        return new SystemStateRecord(useCaseName, row.id(), node.path("timestamp").asLong(), text(node, "nodeId"),
                text(node, "actor"), text(node, "data"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
