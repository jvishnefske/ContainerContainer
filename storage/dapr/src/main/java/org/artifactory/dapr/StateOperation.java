package org.artifactory.dapr;

import java.util.Objects;

/**
 * One operation of a state transaction ({@link DaprClient#transact}).
 *
 * @param kind      upsert, insert-only or delete
 * @param key       the state key
 * @param valueJson the value for upserts and inserts, as JSON; null for deletes
 * @param etag      the etag the stored entry must still have, or null for none (insert never has one)
 */
public record StateOperation(Kind kind, String key, String valueJson, String etag) {

    /** What the operation does. */
    public enum Kind {
        /** Write the value; with an etag only if the stored entry still has it (an absent key never matches). */
        UPSERT,
        /** Write the value only if the key is absent (Dapr first-write concurrency without an etag). */
        INSERT,
        /** Delete the key; with an etag only if the stored entry still has it (an absent key never matches). */
        DELETE
    }

    public StateOperation {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(key, "key");
        if (kind == Kind.DELETE) {
            if (valueJson != null) {
                throw new IllegalArgumentException("a delete carries no value");
            }
        } else {
            Objects.requireNonNull(valueJson, "valueJson");
        }
        if (kind == Kind.INSERT && etag != null) {
            throw new IllegalArgumentException("an insert carries no etag");
        }
    }

    public static StateOperation upsert(String key, String valueJson, String etag) {
        return new StateOperation(Kind.UPSERT, key, valueJson, etag);
    }

    public static StateOperation insert(String key, String valueJson) {
        return new StateOperation(Kind.INSERT, key, valueJson, null);
    }

    public static StateOperation delete(String key, String etag) {
        return new StateOperation(Kind.DELETE, key, null, etag);
    }
}
