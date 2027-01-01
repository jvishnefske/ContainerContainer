package org.artifactory.dapr.state;

import java.util.Objects;

/**
 * One row of a {@link DaprKvTable}.
 *
 * @param id        the row id within its table
 * @param valueJson the row value, as JSON
 * @param etag      the state store's etag for this version of the row
 */
public record KvRow(String id, String valueJson, String etag) {

    public KvRow {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(valueJson, "valueJson");
        Objects.requireNonNull(etag, "etag");
    }
}
