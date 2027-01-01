package org.artifactory.storage.db.keys.dao;

import org.artifactory.storage.db.keys.model.DbTrustedKey;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * Storage of the {@code trusted_keys} table (kid -> key, unique alias). {@link TrustedKeysDao} (JDBC) is the default;
 * {@code org.artifactory.storage.db.dapr.DaprTrustedKeysStore} keeps the same rows in a Dapr state store when
 * {@code artifactory.trustedKeys.store=dapr} (docs/dapr-migration.md, S7).
 */
public interface TrustedKeysStore {

    /**
     * Inserts the key.
     *
     * @throws SQLException when the kid or the alias is taken
     */
    int create(DbTrustedKey key) throws SQLException;

    int delete(String kid) throws SQLException;

    int deleteAll() throws SQLException;

    Optional<DbTrustedKey> findById(String kid) throws SQLException;

    Optional<DbTrustedKey> findByAlias(String alias) throws SQLException;

    List<DbTrustedKey> findAll() throws SQLException;
}
