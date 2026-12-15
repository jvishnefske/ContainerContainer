package org.artifactory.storage.db.traffic.stats.dao;

import org.artifactory.common.config.db.ArtifactoryDbProperties;
import org.artifactory.storage.StorageException;
import org.artifactory.storage.db.traffic.stats.entity.RepoTrafficStatsEntity;
import org.artifactory.storage.db.util.ArtifactoryJdbcHelper;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testng.annotations.Test;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLTransactionRollbackException;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

/**
 * {@link AbstractRepoTrafficStatsDao#additiveMerge} runs a merge again when it lost a lock race. Found by
 * {@link RepoTrafficAdditiveMergeConcurrencyTest}: on Derby, concurrent inserts into a table with an identity column
 * can time out on the identity generator's lock (40XL1), and the merge failed although running it again succeeds.
 */
@Test
public class RepoTrafficMergeRetryTest {

    private static final SQLException LOCK_TIMEOUT =
            new SQLTransactionRollbackException("A lock could not be obtained within the time requested", "40XL1");
    private static final SQLException DUPLICATE_KEY =
            new SQLIntegrityConstraintViolationException("duplicate key", "23505");

    private final RepoTrafficStatsEntity entity = RepoTrafficStatsEntity.builder()
            .updateTime(3_600_000L).action("DOWNLOAD").actor("USER").redirectTarget("DIRECT")
            .originRepoKey("libs-virtual").originRepoType("virtual").originPackageType("maven")
            .repoKey("libs-local").repoType("local").packageType("maven")
            .requestCount(1L).totalTransferredSize(1024L)
            .build();

    private static RepoTrafficHourlyDao dao(ArtifactoryJdbcHelper jdbcHelper, boolean postgres) {
        ArtifactoryDbProperties properties = mock(ArtifactoryDbProperties.class);
        when(properties.isPostgres()).thenReturn(postgres);
        return new RepoTrafficHourlyDao(jdbcHelper, properties);
    }

    public void insertThatTimedOutOnALockRunsAgain() throws SQLException {
        ArtifactoryJdbcHelper jdbcHelper = mock(ArtifactoryJdbcHelper.class);
        when(jdbcHelper.executeUpdate(startsWith("INSERT"), any(Object[].class)))
                .thenThrow(LOCK_TIMEOUT).thenThrow(LOCK_TIMEOUT).thenReturn(1);

        dao(jdbcHelper, false).additiveMerge(entity);

        verify(jdbcHelper, times(3)).executeUpdate(startsWith("INSERT"), any(Object[].class));
    }

    public void lockRaceAfterTheInsertLostRunsTheWholeMergeAgain() throws SQLException {
        ArtifactoryJdbcHelper jdbcHelper = mock(ArtifactoryJdbcHelper.class);
        when(jdbcHelper.executeUpdate(startsWith("INSERT"), any(Object[].class))).thenThrow(DUPLICATE_KEY);
        when(jdbcHelper.executeUpdate(startsWith("UPDATE"), any(Object[].class)))
                .thenThrow(LOCK_TIMEOUT).thenReturn(1);

        dao(jdbcHelper, false).additiveMerge(entity);

        verify(jdbcHelper, times(2)).executeUpdate(startsWith("INSERT"), any(Object[].class));
        verify(jdbcHelper, times(2)).executeUpdate(startsWith("UPDATE"), any(Object[].class));
    }

    public void postgresUpsertThatDeadlockedRunsAgain() throws SQLException {
        ArtifactoryJdbcHelper jdbcHelper = mock(ArtifactoryJdbcHelper.class);
        when(jdbcHelper.executeUpdate(startsWith("INSERT"), any(Object[].class)))
                .thenThrow(new SQLTransactionRollbackException("deadlock detected", "40P01")).thenReturn(1);

        dao(jdbcHelper, true).additiveMerge(entity);

        verify(jdbcHelper, times(2)).executeUpdate(startsWith("INSERT"), any(Object[].class));
    }

    public void mergeThatKeepsLosingGivesUpAfterTheLastAttempt() throws SQLException {
        ArtifactoryJdbcHelper jdbcHelper = mock(ArtifactoryJdbcHelper.class);
        when(jdbcHelper.executeUpdate(anyString(), any(Object[].class))).thenThrow(LOCK_TIMEOUT);

        StorageException failure = expectThrows(StorageException.class,
                () -> dao(jdbcHelper, false).additiveMerge(entity));

        assertSame(failure.getCause(), LOCK_TIMEOUT);
        verify(jdbcHelper, times(AbstractRepoTrafficStatsDao.MERGE_ATTEMPTS))
                .executeUpdate(anyString(), any(Object[].class));
    }

    public void otherFailuresAreNotRunAgain() throws SQLException {
        ArtifactoryJdbcHelper jdbcHelper = mock(ArtifactoryJdbcHelper.class);
        SQLException noSuchTable = new SQLException("Table does not exist", "42X05");
        when(jdbcHelper.executeUpdate(anyString(), any(Object[].class))).thenThrow(noSuchTable);

        assertThrows(StorageException.class, () -> dao(jdbcHelper, false).additiveMerge(entity));

        verify(jdbcHelper, times(1)).executeUpdate(anyString(), any(Object[].class));
    }

    public void lockRaceInsideACallersTransactionIsNotRunAgain() throws SQLException {
        // The database rolled back the whole transaction, so running only the merge again would lose the caller's work.
        ArtifactoryJdbcHelper jdbcHelper = mock(ArtifactoryJdbcHelper.class);
        when(jdbcHelper.executeUpdate(anyString(), any(Object[].class))).thenThrow(LOCK_TIMEOUT);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(StorageException.class, () -> dao(jdbcHelper, false).additiveMerge(entity));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }

        verify(jdbcHelper, times(1)).executeUpdate(anyString(), any(Object[].class));
    }

    public void lockRacesAreToldApartFromOtherFailures() {
        assertTrue(AbstractRepoTrafficStatsDao.isLockRace(new StorageException("wrapped", LOCK_TIMEOUT)));
        assertTrue(AbstractRepoTrafficStatsDao.isLockRace(new SQLException("serialization failure", "40001")));
        assertTrue(AbstractRepoTrafficStatsDao.isLockRace(
                new SQLException("Too much contention on sequence", "X0Y84")));
        assertFalse(AbstractRepoTrafficStatsDao.isLockRace(DUPLICATE_KEY));
        assertFalse(AbstractRepoTrafficStatsDao.isLockRace(new SQLException("no state")));
        assertFalse(AbstractRepoTrafficStatsDao.isLockRace(null));
    }
}
