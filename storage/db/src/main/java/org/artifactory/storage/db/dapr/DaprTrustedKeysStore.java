package org.artifactory.storage.db.dapr;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.state.DaprKvTable;
import org.artifactory.dapr.state.KvRow;
import org.artifactory.storage.db.keys.dao.TrustedKeysStore;
import org.artifactory.storage.db.keys.model.DbTrustedKey;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The {@code trusted_keys} table on a Dapr state store ({@link DaprKvTable} {@code trusted_keys}, row id = kid),
 * selected with {@code artifactory.trustedKeys.store=dapr}. The unique index on {@code alias} is kept by
 * {@link DaprKvTable#insertIf}: the alias check and the insert are atomic against other inserts. Rows never change
 * after insert (the JDBC DAO has no update), so the check cannot go stale.
 * <p>
 * Reads map absent {@code issued}/{@code expiry} to 0 as {@code ResultSet.getLong} does in
 * {@link org.artifactory.storage.db.keys.dao.TrustedKeysDao}, so both stores build the same {@link DbTrustedKey}.
 */
public class DaprTrustedKeysStore implements TrustedKeysStore {

    /** The table name in the state store. */
    public static final String TABLE = "trusted_keys";

    private final DaprKvTable table;
    private final ObjectMapper mapper = new ObjectMapper();

    public DaprTrustedKeysStore(DaprKvTable table) {
        this.table = table;
    }

    @Override
    public int create(DbTrustedKey key) throws SQLException {
        if (key.getAlias() == null) {
            // alias is NOT NULL in every dialect's trusted_keys
            throw new SQLException("Trusted key '" + key.getKid() + "': alias is required", "23502");
        }
        String row = row(key);
        boolean inserted = DaprSql.call("create trusted key " + key.getKid(), () -> table.insertIf(key.getKid(), row,
                rows -> rows.stream().noneMatch(r -> Objects.equals(key(r).getAlias(), key.getAlias()))));
        if (!inserted) {
            throw new SQLException("Trusted key '" + key.getKid() + "' or its alias '" + key.getAlias()
                    + "' already exists", "23505");
        }
        return 1;
    }

    @Override
    public int delete(String kid) throws SQLException {
        return DaprSql.call("delete trusted key " + kid, () -> table.delete(kid)) ? 1 : 0;
    }

    @Override
    public int deleteAll() throws SQLException {
        return DaprSql.call("delete all trusted keys", () -> table.deleteAll(row -> true));
    }

    @Override
    public Optional<DbTrustedKey> findById(String kid) throws SQLException {
        return DaprSql.call("read trusted key " + kid, () -> table.get(kid).map(this::key));
    }

    @Override
    public Optional<DbTrustedKey> findByAlias(String alias) throws SQLException {
        return findAll().stream().filter(k -> alias.equals(k.getAlias())).findFirst();
    }

    @Override
    public List<DbTrustedKey> findAll() throws SQLException {
        return DaprSql.call("read trusted keys", () -> {
            List<DbTrustedKey> keys = new ArrayList<>();
            for (KvRow row : table.list()) {
                keys.add(key(row));
            }
            return keys;
        });
    }

    private String row(DbTrustedKey key) {
        ObjectNode node = mapper.createObjectNode();
        node.put("trustedKey", key.getTrustedKey());
        node.put("fingerprint", key.getFingerprint());
        node.put("type", key.getType());
        node.put("alias", key.getAlias());
        node.put("issued", key.getIssued());
        node.put("issuedBy", key.getIssuedBy());
        node.put("expiry", key.getExpiry());
        return node.toString();
    }

    private DbTrustedKey key(KvRow row) {
        JsonNode node;
        try {
            node = mapper.readTree(row.valueJson());
        } catch (JsonProcessingException e) {
            throw new DaprException("trusted key " + row.id() + " is not JSON: " + e.getOriginalMessage(), e);
        }
        return DbTrustedKey.builder()
                .kid(row.id())
                .trustedKey(text(node, "trustedKey"))
                .fingerprint(text(node, "fingerprint"))
                .type(text(node, "type"))
                .alias(text(node, "alias"))
                .issued(node.path("issued").asLong(0))
                .issuedBy(text(node, "issuedBy"))
                .expiry(node.path("expiry").asLong(0))
                .build();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
