package org.artifactory.storage.db.dapr;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.state.DaprKvTable;
import org.artifactory.dapr.state.KvRow;
import org.artifactory.storage.db.fs.dao.ConfigsStore;
import org.jfrog.storage.wrapper.BlobWrapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * The {@code configs} table on a Dapr state store ({@link DaprKvTable} {@code configs}), selected with
 * {@code artifactory.configs.store=dapr}. A row is {@code {"lastModified": <epoch ms>, "data": "<base64>"}}; the data
 * is kept as bytes (base64) because the JDBC column is a BLOB and some configs are binary.
 * <p>
 * The optimistic update {@link #updateConfigWithExpectedLastModification} compares {@code lastModified} and then
 * writes with the row's etag, so a concurrent writer between the compare and the write makes it re-read and compare
 * again, as the JDBC {@code UPDATE ... WHERE last_modified = ?} does atomically. Row counts and null returns match
 * {@link org.artifactory.storage.db.fs.dao.ConfigsDao}; creating an existing config fails with an
 * {@link SQLException} as the primary key violation does.
 * <p>
 * Limits: a row (data as base64 plus a little JSON) must fit in one sidecar request ({@code --max-body-size},
 * 4 MiB by default, so about 3 MiB of config data); writes do not join the caller's database transaction.
 */
public class DaprConfigsStore implements ConfigsStore {

    /** The table name in the state store. */
    public static final String TABLE = "configs";

    private final DaprKvTable table;
    private final ObjectMapper mapper = new ObjectMapper();

    public DaprConfigsStore(DaprKvTable table) {
        this.table = table;
    }

    @Override
    public int createConfig(String name, String data, long lastModification)
            throws SQLException, UnsupportedEncodingException {
        return createConfig(name, new BlobWrapper(data), lastModification);
    }

    @Override
    public int createConfig(String name, BlobWrapper blobWrapper, long lastModification) throws SQLException {
        String row = row(lastModification, bytes(blobWrapper));
        boolean inserted = DaprSql.call("create config " + name, () -> table.insert(name, row));
        if (!inserted) {
            throw new SQLException("Config '" + name + "' already exists", "23505");
        }
        return 1;
    }

    @Override
    public boolean hasConfig(String name) throws SQLException {
        return DaprSql.call("read config " + name, () -> table.get(name).isPresent());
    }

    @Override
    public InputStream loadStreamConfig(String name) throws SQLException {
        byte[] data = load(name);
        return data == null ? null : new ByteArrayInputStream(data);
    }

    @Override
    public String loadConfig(String name) throws SQLException {
        byte[] data = load(name);
        return data == null ? null : new String(data, StandardCharsets.UTF_8);
    }

    private byte[] load(String name) throws SQLException {
        return DaprSql.call("read config " + name, () -> table.get(name).map(this::data).orElse(null));
    }

    @Override
    public int updateConfig(String name, String data, long lastModification)
            throws SQLException, UnsupportedEncodingException {
        return updateConfig(name, new BlobWrapper(data), lastModification);
    }

    @Override
    public int updateConfig(String name, BlobWrapper blobWrapper, Long lastModification) throws SQLException {
        byte[] data = bytes(blobWrapper);
        return DaprSql.call("update config " + name, () -> table.update(name,
                current -> row(lastModification == null ? lastModified(current) : lastModification, data))) ? 1 : 0;
    }

    @Override
    public int updateConfigWithExpectedLastModification(String name, long expectedLastModified, long lastModified,
            BlobWrapper blobWrapper) throws SQLException {
        byte[] data = bytes(blobWrapper);
        return DaprSql.call("update config " + name, () -> table.update(name,
                current -> lastModified(current) == expectedLastModified ? row(lastModified, data) : null)) ? 1 : 0;
    }

    @Override
    public int deleteConfig(String name) throws SQLException {
        return DaprSql.call("delete config " + name, () -> table.delete(name)) ? 1 : 0;
    }

    /** {@code DELETE FROM configs WHERE config_name LIKE ? AND last_modified < ?}. */
    @Override
    public int deleteConfig(String name, long lastModifiedBefore) throws SQLException {
        Pattern like = like(name);
        return DaprSql.call("delete configs like " + name, () -> table.deleteAll(
                row -> like.matcher(row.id()).matches() && lastModified(row) < lastModifiedBefore));
    }

    /** An SQL LIKE pattern as a regular expression: {@code %} any run, {@code _} one character, no escape. */
    static Pattern like(String pattern) {
        StringBuilder regex = new StringBuilder();
        StringBuilder literal = new StringBuilder();
        for (char c : pattern.toCharArray()) {
            if (c == '%' || c == '_') {
                if (!literal.isEmpty()) {
                    regex.append(Pattern.quote(literal.toString()));
                    literal.setLength(0);
                }
                regex.append(c == '%' ? ".*" : ".");
            } else {
                literal.append(c);
            }
        }
        if (!literal.isEmpty()) {
            regex.append(Pattern.quote(literal.toString()));
        }
        return Pattern.compile(regex.toString(), Pattern.DOTALL);
    }

    private String row(long lastModified, byte[] data) {
        ObjectNode node = mapper.createObjectNode();
        node.put("lastModified", lastModified);
        node.put("data", Base64.getEncoder().encodeToString(data));
        return node.toString();
    }

    private long lastModified(KvRow row) {
        return json(row).path("lastModified").asLong();
    }

    private byte[] data(KvRow row) {
        return Base64.getDecoder().decode(json(row).path("data").asText(""));
    }

    private JsonNode json(KvRow row) {
        try {
            return mapper.readTree(row.valueJson());
        } catch (JsonProcessingException e) {
            throw new DaprException("config row " + row.id() + " is not JSON: " + e.getOriginalMessage(), e);
        }
    }

    /** The blob's bytes; a known length bounds the read, as JDBC's setBinaryStream(length) does. */
    private static byte[] bytes(BlobWrapper blob) throws SQLException {
        try (InputStream in = blob.getInputStream()) {
            long length = blob.getLength();
            return length >= 0 ? in.readNBytes((int) Math.min(length, Integer.MAX_VALUE)) : in.readAllBytes();
        } catch (IOException e) {
            throw new SQLException("Failed to read config data: " + e.getMessage(), e);
        }
    }
}
