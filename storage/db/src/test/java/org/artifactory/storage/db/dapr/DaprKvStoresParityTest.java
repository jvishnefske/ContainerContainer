package org.artifactory.storage.db.dapr;

import org.apache.commons.io.IOUtils;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.state.DaprKvTable;
import org.artifactory.storage.db.fs.dao.ConfigsDao;
import org.artifactory.storage.db.fs.dao.ConfigsStore;
import org.artifactory.storage.db.itest.DbBaseTest;
import org.artifactory.storage.db.keys.dao.TrustedKeysDao;
import org.artifactory.storage.db.keys.dao.TrustedKeysStore;
import org.artifactory.storage.db.keys.model.DbTrustedKey;
import org.artifactory.storage.db.monitor.SystemStateRecord;
import org.artifactory.storage.db.monitor.SystemStatesDao;
import org.artifactory.storage.db.monitor.SystemStatesStore;
import org.jfrog.storage.wrapper.BlobWrapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.testng.annotations.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S7 parity: the same scenario runs against the JDBC DAO (Derby) and the Dapr store (in-process fake with daprd's
 * semantics) and must observe the same results, row counts, nulls and constraint failures included.
 */
public class DaprKvStoresParityTest extends DbBaseTest {

    @Autowired
    private ConfigsDao configsDao;

    @Autowired
    private SystemStatesDao systemStatesDao;

    @Autowired
    private TrustedKeysDao trustedKeysDao;

    private final InMemoryDaprClient dapr = new InMemoryDaprClient();

    @Test
    public void configsBehaveAsTheJdbcDao() throws Exception {
        String prefix = "parity-" + UUID.randomUUID() + ".";
        List<Object> jdbc = configsScenario(configsDao, prefix);
        List<Object> onDapr = configsScenario(
                new DaprConfigsStore(new DaprKvTable(dapr, "statestore", DaprConfigsStore.TABLE)), prefix);
        assertThat(onDapr).containsExactlyElementsOf(jdbc);
    }

    @Test
    public void systemStatesBehaveAsTheJdbcDao() throws Exception {
        String useCase = "parity.use:case#" + UUID.randomUUID();
        List<Object> jdbc = systemStatesScenario(systemStatesDao, useCase);
        List<Object> onDapr = systemStatesScenario(new DaprSystemStatesStore(dapr, "statestore"), useCase);
        assertThat(onDapr).containsExactlyElementsOf(jdbc);
    }

    @Test
    public void trustedKeysBehaveAsTheJdbcDao() throws Exception {
        trustedKeysDao.deleteAll();
        List<Object> jdbc = trustedKeysScenario(trustedKeysDao);
        List<Object> onDapr = trustedKeysScenario(
                new DaprTrustedKeysStore(new DaprKvTable(dapr, "statestore", DaprTrustedKeysStore.TABLE)));
        assertThat(onDapr).containsExactlyElementsOf(jdbc);
    }

    private static List<Object> configsScenario(ConfigsStore store, String p) throws Exception {
        List<Object> seen = new ArrayList<>();
        String a = p + "a";
        seen.add(store.hasConfig(a));
        seen.add(store.loadConfig(a));
        seen.add(store.loadStreamConfig(a));
        seen.add(store.createConfig(a, "data", 10));
        seen.add(fails(() -> store.createConfig(a, "again", 11)));
        seen.add(store.hasConfig(a));
        seen.add(store.loadConfig(a));

        byte[] binary = new byte[1024];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) i;
        }
        seen.add(store.createConfig(p + "bin", new BlobWrapper(new ByteArrayInputStream(binary), binary.length), 1));
        seen.add(base64(store.loadStreamConfig(p + "bin")));
        seen.add(store.createConfig(p + "unknown-length", new BlobWrapper(new ByteArrayInputStream(binary)), 1));
        seen.add(base64(store.loadStreamConfig(p + "unknown-length")));
        seen.add(store.createConfig(p + "utf8", "ünïcødé ✓", 1));
        seen.add(store.loadConfig(p + "utf8"));

        seen.add(store.updateConfig(a, "new", 20));
        seen.add(store.loadConfig(a));
        seen.add(store.updateConfig(p + "absent", "x", 1));
        seen.add(store.updateConfig(a, new BlobWrapper("kept"), null));
        // the null update kept last_modified 20: the compare-and-set at 20 wins, the one at the old 20 then loses
        seen.add(store.updateConfigWithExpectedLastModification(a, 20, 30, new BlobWrapper("cas")));
        seen.add(store.updateConfigWithExpectedLastModification(a, 20, 40, new BlobWrapper("stale")));
        seen.add(store.updateConfigWithExpectedLastModification(p + "absent", 0, 1, new BlobWrapper("x")));
        seen.add(store.loadConfig(a));

        store.createConfig(p + "x_backup_1", "old", 5);
        store.createConfig(p + "x_backup_2", "new", 50);
        store.createConfig(p + "xZbackup_3", "old, matched by _", 6);
        store.createConfig(p + "y_backup_4", "old, other name", 1);
        seen.add(store.deleteConfig(p + "x_backup_%", 30));
        for (String name : List.of("x_backup_1", "x_backup_2", "xZbackup_3", "y_backup_4")) {
            seen.add(name + "=" + store.hasConfig(p + name));
        }

        seen.add(store.deleteConfig(a));
        seen.add(store.deleteConfig(a));
        seen.add(store.hasConfig(a));
        seen.add(store.deleteConfig(p + "%", Long.MAX_VALUE));
        return seen;
    }

    private static List<Object> systemStatesScenario(SystemStatesStore store, String uc) throws Exception {
        List<Object> seen = new ArrayList<>();
        seen.add(store.findByUseCaseSince(uc, 0));
        store.upsert(uc, "r1", 100, "n1", "me", "{\"a\":1}");
        store.upsert(uc, "r2", 200, "n1", null, null);
        store.upsert(uc, "r1", 300, "n2", "you", "{\"a\":2}");
        store.upsert(uc + ".other", "r1", 400, "n1", "me", "x");
        seen.add(fails(() -> store.upsert(uc, "r3", 1, null, "me", "x")));
        seen.add(sorted(store.findByUseCaseSince(uc, 0)));
        seen.add(sorted(store.findByUseCaseSince(uc, 200)));
        seen.add(store.deleteByUseCaseOlderThan(uc, 250));
        seen.add(sorted(store.findByUseCaseSince(uc, 0)));
        seen.add(store.deleteByUseCaseAndId(uc, "r1"));
        seen.add(store.deleteByUseCaseAndId(uc, "r1"));
        seen.add(store.findByUseCaseSince(uc, 0));
        seen.add(store.findByUseCaseSince(uc + ".other", 0));
        seen.add(store.deleteByUseCaseOlderThan(uc + ".other", Long.MAX_VALUE));
        return seen;
    }

    private static List<Object> trustedKeysScenario(TrustedKeysStore store) throws Exception {
        List<Object> seen = new ArrayList<>();
        DbTrustedKey k1 = key("k1", "alias-1", 1000L, null, 0L);
        DbTrustedKey k2 = key("k2", "alias-2", 1000L, "admin", 5000L);
        seen.add(store.findAll());
        seen.add(store.create(k1));
        seen.add(store.create(k2));
        seen.add(fails(() -> store.create(key("k1", "alias-3", 1L, null, 0L))));
        seen.add(fails(() -> store.create(key("k3", "alias-1", 1L, null, 0L))));
        seen.add(fails(() -> store.create(key("k4", null, 1L, null, 0L))));
        seen.add(store.findById("k1"));
        seen.add(store.findById("nope"));
        seen.add(store.findByAlias("alias-2"));
        seen.add(store.findByAlias("nope"));
        List<DbTrustedKey> all = new ArrayList<>(store.findAll());
        all.sort(Comparator.comparing(DbTrustedKey::getKid));
        seen.add(all);
        seen.add(store.delete("k1"));
        seen.add(store.delete("k1"));
        seen.add(store.create(key("k3", "alias-1", 2000L, null, 0L)));
        seen.add(store.deleteAll());
        seen.add(store.findAll());
        return seen;
    }

    private static DbTrustedKey key(String kid, String alias, Long issued, String issuedBy, Long expiry) {
        return DbTrustedKey.builder().kid(kid).trustedKey("-----BEGIN PGP PUBLIC KEY BLOCK----- " + kid)
                .fingerprint("fp-" + kid).type("PGP").alias(alias).issued(issued).issuedBy(issuedBy).expiry(expiry)
                .build();
    }

    private static List<SystemStateRecord> sorted(List<SystemStateRecord> records) {
        List<SystemStateRecord> copy = new ArrayList<>(records);
        copy.sort(Comparator.comparing(SystemStateRecord::id));
        return copy;
    }

    private static String base64(InputStream in) throws IOException {
        return in == null ? null : Base64.getEncoder().encodeToString(IOUtils.toByteArray(in));
    }

    /** A call that must fail with an {@link SQLException}; the result is the fact that it did, not the message. */
    private static String fails(SqlCall call) throws Exception {
        try {
            call.run();
            return "succeeded";
        } catch (SQLException e) {
            return "SQLException";
        }
    }

    @FunctionalInterface
    private interface SqlCall {
        void run() throws Exception;
    }
}
