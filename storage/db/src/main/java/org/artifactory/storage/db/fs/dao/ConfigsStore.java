package org.artifactory.storage.db.fs.dao;

import org.jfrog.storage.wrapper.BlobWrapper;

import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.sql.SQLException;

/**
 * Storage of the {@code configs} table (name -> data, last modification time): the seam between
 * {@link org.artifactory.storage.db.fs.service.ConfigsServiceImpl} and its backing store. {@link ConfigsDao} (JDBC) is
 * the default; {@code org.artifactory.storage.db.dapr.DaprConfigsStore} keeps the same rows in a Dapr state store
 * when {@code artifactory.configs.store=dapr} (docs/dapr-migration.md, S7).
 * <p>
 * Return values are row counts as JDBC reports them (0 or 1 for single-name calls).
 */
public interface ConfigsStore {

    int createConfig(String name, String data, long lastModification)
            throws SQLException, UnsupportedEncodingException;

    int createConfig(String name, BlobWrapper blobWrapper, long lastModification) throws SQLException;

    boolean hasConfig(String name) throws SQLException;

    /** The config's data, buffered, or null when there is no such config. */
    InputStream loadStreamConfig(String name) throws SQLException;

    /** The config's data as UTF-8 text, or null when there is no such config. */
    String loadConfig(String name) throws SQLException;

    int updateConfig(String name, String data, long lastModification)
            throws UnsupportedEncodingException, SQLException;

    /** Replaces the data; a null {@code lastModification} keeps the stored one. */
    int updateConfig(String name, BlobWrapper blobWrapper, Long lastModification) throws SQLException;

    /** Replaces data and last modification only while the stored last modification is {@code expectedLastModified}. */
    int updateConfigWithExpectedLastModification(String name, long expectedLastModified, long lastModified,
            BlobWrapper blobWrapper) throws SQLException;

    int deleteConfig(String name) throws SQLException;

    /** Deletes the configs whose name matches the SQL LIKE pattern {@code name} and modified before the time. */
    int deleteConfig(String name, long lastModifiedBefore) throws SQLException;
}
