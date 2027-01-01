package org.artifactory.dapr.state;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.StateEntry;
import org.artifactory.dapr.StateOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A key/value table on a Dapr state store, for the fork's KV-shaped database tables (S7 in
 * docs/dapr-migration.md): single-key reads and writes with optimistic concurrency, plus full scans of small tables.
 * <p>
 * Layout in the state store (component {@code store}):
 * <ul>
 *     <li>row {@code id} of table {@code t} is the state key {@code t:id}, its value the row's JSON;</li>
 *     <li>the key {@code t#index} holds the table's row ids ({@code {"ids":[...]}}, sorted).</li>
 * </ul>
 * Dapr state stores have no portable key listing (the query API is alpha and most stores lack it), so the index is
 * what makes scans possible. Inserts and deletes change the row and the index in one state transaction guarded by
 * the index's etag, so the index and the rows never disagree and concurrent inserts of one id cannot both win.
 * Updates change only the row, guarded by the row's etag (an optimistic update: the etag replaces the
 * {@code last_modified} compare-and-set of the JDBC DAOs). The store must support transactions (state.sqlite,
 * state.postgresql, state.redis, ...).
 * <p>
 * Every row write contends on nothing but its own row; inserts and deletes of one table contend on the index, which
 * suits tables that change rarely (configs, trusted keys, operational states). Lost races are retried up to
 * {@value #MAX_ATTEMPTS} times, then the operation fails with a {@link DaprException}. A row and the index each
 * travel in one sidecar request, so each must stay under the sidecar's {@code --max-body-size} (4 MiB by default).
 * <p>
 * The table does not join a JDBC transaction: a write is committed when the call returns, whatever the caller's
 * database transaction does afterwards.
 */
public final class DaprKvTable {

    /** Attempts per operation before a lost race becomes an error. */
    public static final int MAX_ATTEMPTS = 32;
    /** Keys per bulk read of a scan. */
    static final int BULK_BATCH = 100;

    private final DaprClient client;
    private final String store;
    private final String table;
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * @param client the sidecar client
     * @param store  the state store component (for example {@code statestore})
     * @param table  the table name: not blank, without {@code :} or {@code #} (they delimit keys)
     */
    public DaprKvTable(DaprClient client, String store, String table) {
        this.client = Objects.requireNonNull(client, "client");
        this.store = Objects.requireNonNull(store, "store");
        Objects.requireNonNull(table, "table");
        if (table.isBlank() || table.contains(":") || table.contains("#")) {
            throw new IllegalArgumentException("table name must be non-blank without ':' or '#': '" + table + "'");
        }
        this.table = table;
    }

    public String getTable() {
        return table;
    }

    /** The state key of row {@code id}. */
    public String rowKey(String id) {
        return table + ":" + Objects.requireNonNull(id, "id");
    }

    /** The state key of this table's index. */
    public String indexKey() {
        return table + "#index";
    }

    /** Row {@code id}, or empty when the table has none. */
    public Optional<KvRow> get(String id) {
        return client.getState(store, rowKey(id)).map(e -> new KvRow(id, e.valueJson(), e.etag()));
    }

    /** Inserts row {@code id}. @return false (and changes nothing) when the row exists */
    public boolean insert(String id, String valueJson) {
        return insertIf(id, valueJson, null);
    }

    /**
     * Inserts row {@code id} when the table has no such row and {@code allowed} accepts the table's current rows
     * (a uniqueness check over a non-key column, for example). The check and the insert are atomic: a concurrent
     * insert or delete changes the index etag, and the insert then re-runs the check.
     *
     * @param allowed a check over all current rows, or null for none
     * @return false (and changes nothing) when the row exists or {@code allowed} refused
     */
    public boolean insertIf(String id, String valueJson, Predicate<List<KvRow>> allowed) {
        Objects.requireNonNull(valueJson, "valueJson");
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Index index = index();
            if (index.ids().contains(id)) {
                return false;
            }
            if (allowed != null && !allowed.test(rows(index.ids()))) {
                return false;
            }
            TreeSet<String> ids = new TreeSet<>(index.ids());
            ids.add(id);
            // The row write needs no check of its own: the index etag serialises inserts and deletes of the table.
            if (commit(List.of(StateOperation.upsert(indexKey(), indexJson(ids), index.etag()),
                    StateOperation.upsert(rowKey(id), valueJson, null)))) {
                return true;
            }
        }
        throw contended("insert " + id);
    }

    /**
     * Replaces row {@code id} if it still has {@code etag}.
     *
     * @return false when the row is gone or changed since {@code etag}
     */
    public boolean replace(String id, String valueJson, String etag) {
        try {
            client.saveState(store, rowKey(id), valueJson, etag);
            return true;
        } catch (DaprEtagMismatchException e) {
            return false;
        }
    }

    /**
     * Rewrites row {@code id} with {@code change}, applied to the current row and re-applied when another writer
     * wins the race. {@code change} returns the new value, or null to leave the row as it is.
     *
     * @return true when the row was rewritten; false when it is absent or {@code change} returned null
     */
    public boolean update(String id, Function<KvRow, String> change) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Optional<KvRow> row = get(id);
            if (row.isEmpty()) {
                return false;
            }
            String next = change.apply(row.get());
            if (next == null) {
                return false;
            }
            if (replace(id, next, row.get().etag())) {
                return true;
            }
        }
        throw contended("update " + id);
    }

    /**
     * Writes row {@code id}, inserting it when absent (last write wins).
     *
     * @return true when the row was inserted, false when it replaced an existing row
     */
    public boolean put(String id, String valueJson) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (update(id, row -> valueJson)) {
                return false;
            }
            if (insert(id, valueJson)) {
                return true;
            }
        }
        throw contended("put " + id);
    }

    /** Deletes row {@code id}. @return true when a row was deleted */
    public boolean delete(String id) {
        return deleteIf(id, null);
    }

    /**
     * Deletes row {@code id} if {@code condition} accepts its current version (re-checked when another writer wins
     * the race).
     *
     * @param condition a check of the current row, or null for none
     * @return true when the row was deleted
     */
    public boolean deleteIf(String id, Predicate<KvRow> condition) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Index index = index();
            Optional<KvRow> row = get(id);
            if (row.isEmpty() || (condition != null && !condition.test(row.get()))) {
                return false;
            }
            TreeSet<String> ids = new TreeSet<>(index.ids());
            ids.remove(id);
            if (commit(List.of(StateOperation.delete(rowKey(id), row.get().etag()),
                    StateOperation.upsert(indexKey(), indexJson(ids), index.etag())))) {
                return true;
            }
        }
        throw contended("delete " + id);
    }

    /**
     * Deletes every row {@code condition} accepts, each re-checked against its current version.
     *
     * @return the number of rows deleted
     */
    public int deleteAll(Predicate<KvRow> condition) {
        int deleted = 0;
        for (KvRow row : list()) {
            if (condition.test(row) && deleteIf(row.id(), condition)) {
                deleted++;
            }
        }
        return deleted;
    }

    /** Every row of the table, in id order. Not a snapshot: rows written during the scan may or may not show. */
    public List<KvRow> list() {
        return rows(index().ids());
    }

    private List<KvRow> rows(TreeSet<String> ids) {
        List<KvRow> rows = new ArrayList<>(ids.size());
        List<String> batch = new ArrayList<>(BULK_BATCH);
        for (String id : ids) {
            batch.add(rowKey(id));
            if (batch.size() == BULK_BATCH) {
                readInto(batch, rows);
                batch.clear();
            }
        }
        readInto(batch, rows);
        return rows;
    }

    private void readInto(List<String> keys, List<KvRow> rows) {
        if (keys.isEmpty()) {
            return;
        }
        int prefix = table.length() + 1;
        for (StateEntry entry : client.getBulkState(store, keys)) {
            rows.add(new KvRow(entry.key().substring(prefix), entry.valueJson(), entry.etag()));
        }
    }

    /** The index and its etag, created empty on first use. */
    private Index index() {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Optional<StateEntry> entry = client.getState(store, indexKey());
            if (entry.isPresent()) {
                return new Index(parseIds(entry.get().valueJson()), entry.get().etag());
            }
            try {
                client.insertState(store, indexKey(), indexJson(new TreeSet<>()));
            } catch (DaprEtagMismatchException e) {
                // another writer created it first: read theirs
            }
        }
        throw contended("create the index");
    }

    private boolean commit(List<StateOperation> operations) {
        try {
            client.transact(store, operations);
            return true;
        } catch (DaprEtagMismatchException e) {
            return false;
        }
    }

    private TreeSet<String> parseIds(String json) {
        TreeSet<String> ids = new TreeSet<>();
        try {
            for (JsonNode id : mapper.readTree(json).path("ids")) {
                ids.add(id.asText());
            }
        } catch (JsonProcessingException e) {
            throw new DaprException("index " + indexKey() + " is not JSON: " + e.getOriginalMessage(), e);
        }
        return ids;
    }

    private String indexJson(TreeSet<String> ids) {
        ObjectNode node = mapper.createObjectNode();
        ArrayNode array = node.putArray("ids");
        ids.forEach(array::add);
        return node.toString();
    }

    private DaprException contended(String what) {
        return new DaprException("Dapr table " + table + ": gave up to " + what + " after " + MAX_ATTEMPTS
                + " lost races", 409, "ERR_STATE_CONTENDED");
    }

    private record Index(TreeSet<String> ids, String etag) {
    }
}
