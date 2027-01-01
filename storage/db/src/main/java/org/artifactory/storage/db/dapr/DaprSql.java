package org.artifactory.storage.db.dapr;

import org.artifactory.dapr.DaprException;

import java.sql.SQLException;

/**
 * Runs Dapr state calls behind the JDBC-shaped store interfaces: a sidecar failure becomes the {@link SQLException}
 * the callers already handle (they turn it into a {@code StorageException}), so the error paths stay the ones the
 * JDBC DAOs have.
 */
final class DaprSql {

    /** A call that may fail with a {@link DaprException} or an {@link SQLException}. */
    @FunctionalInterface
    interface Call<T> {
        T run() throws SQLException;
    }

    private DaprSql() {
    }

    static <T> T call(String what, Call<T> call) throws SQLException {
        try {
            return call.run();
        } catch (DaprException e) {
            throw new SQLException("Dapr state store: failed to " + what + ": " + e.getMessage(), e);
        }
    }
}
