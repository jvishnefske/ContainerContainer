package org.artifactory.dapr;

import java.util.Objects;

/**
 * A state store entry: its key, its value as a JSON document and the etag the store assigned to that version.
 *
 * @param key       the state key
 * @param valueJson the stored value, as JSON
 * @param etag      the store's etag for this version (never null)
 */
public record StateEntry(String key, String valueJson, String etag) {

    public StateEntry {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(valueJson, "valueJson");
        Objects.requireNonNull(etag, "etag");
    }
}
