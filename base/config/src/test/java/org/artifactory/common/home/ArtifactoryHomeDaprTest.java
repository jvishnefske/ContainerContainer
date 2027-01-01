package org.artifactory.common.home;

import com.jfrog.sysconf.SysConfig;
import org.artifactory.common.ConstantValues;
import org.artifactory.common.config.db.ArtifactoryDbProperties;
import org.artifactory.common.dapr.DaprSysConfig;
import org.artifactory.dapr.DaprSidecarSettings;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.test.TestUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D6 end to end through {@link ArtifactoryHome}: with the Dapr switches set, the master key, the database settings
 * and system properties come from a sidecar (a fake daprd over real HTTP on loopback), with the files as fallback;
 * without them nothing changes.
 */
class ArtifactoryHomeDaprTest {

    private static final String FILE_MASTER_KEY = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String DAPR_MASTER_KEY = "0123456789abcdef0123456789abcdef";

    private InMemoryDaprClient dapr;
    private FakeDaprdServer daprd;
    private File homeDir;
    private ArtifactoryHome home;

    @BeforeEach
    void start() throws IOException {
        dapr = new InMemoryDaprClient();
        daprd = new FakeDaprdServer(dapr);
        homeDir = TestUtils.createTempDir(ArtifactoryHomeDaprTest.class);
        Path security = homeDir.toPath().resolve("var/etc/security");
        Files.createDirectories(security);
        Files.writeString(security.resolve("master.key"), FILE_MASTER_KEY, StandardCharsets.UTF_8);
        System.setProperty("jf.shared.database.type", "postgresql");
        System.setProperty("jf.shared.database.driver", "org.postgresql.Driver");
        System.setProperty("jf.shared.database.url", "jdbc:postgresql://file-host/artifactory");
        System.setProperty("jf.shared.database.username", "file-user");
        System.setProperty("jf.shared.database.password", "file-password");
        System.setProperty("jf." + DaprSidecarSettings.ENDPOINT, daprd.endpoint().toString());
        System.setProperty("jf." + DaprSidecarSettings.STARTUP_WAIT_SECONDS, "1");
    }

    @AfterEach
    void stop() {
        if (home != null) {
            home.closeDaprConfiguration();
        }
        daprd.close();
        System.getProperties().keySet().stream().map(String::valueOf).filter(k -> k.startsWith("jf."))
                .toList().forEach(System::clearProperty);
        ArtifactoryHome.unbind();
    }

    @Test
    void offByDefault() {
        home = new ArtifactoryHome(homeDir.getAbsolutePath());

        assertFalse(home.getSysConfig() instanceof DaprSysConfig);
        assertEquals(FILE_MASTER_KEY, home.getSysConfig().helper().getMasterKey().orElseThrow());
        assertEquals("file-password", home.initDBProperties().getPassword());
        assertTrue(home.getDaprSecretOverrides().isEmpty());
        assertTrue(daprd.requests().isEmpty(), "no sidecar call with the switches off");
    }

    @Test
    void secretsWinOverSystemYamlAndTheMasterKeyFile() {
        dapr.putSecret("secretstore", "artifactory", Map.of(
                "shared.security.masterKey", DAPR_MASTER_KEY,
                "shared.database.password", "dapr-password",
                "shared.database.url", "jdbc:postgresql://dapr-host/artifactory",
                "binarystore.s3-storage-v3.credential", "s3"));
        System.setProperty("jf." + DaprSidecarSettings.SECRETS_STORE, "secretstore");

        home = new ArtifactoryHome(homeDir.getAbsolutePath());

        assertInstanceOf(DaprSysConfig.class, home.getSysConfig());
        assertEquals(DAPR_MASTER_KEY, home.getSysConfig().helper().getMasterKey().orElseThrow());
        ArtifactoryDbProperties db = home.initDBProperties();
        assertEquals("dapr-password", db.getPassword());
        assertEquals("jdbc:postgresql://dapr-host/artifactory", db.getConnectionUrl());
        assertEquals("file-user", db.getUsername(), "a key the secret does not hold keeps its file value");
        // a service key falls back to the secret's shared key, as SysConfig itself falls back
        assertEquals("dapr-password", home.getSysConfig().get("artifactory.database.password").orElseThrow());
        assertEquals("s3", home.getDaprSecretOverrides().orElseThrow()
                .binaryStoreParams("s3-storage-v3").get("credential"));
        assertEquals(1, daprd.requests().stream().filter(r -> r.path().startsWith("/v1.0/secrets/")).count(),
                "the secret is read once, at startup");
    }

    @Test
    void theSecretNameIsConfigurable() {
        dapr.putSecret("kubernetes", "rt-secrets", Map.of("shared.database.username", "dapr-user"));
        System.setProperty("jf." + DaprSidecarSettings.SECRETS_STORE, "kubernetes");
        System.setProperty("jf." + DaprSidecarSettings.SECRETS_NAME, "rt-secrets");

        home = new ArtifactoryHome(homeDir.getAbsolutePath());

        assertEquals("dapr-user", home.initDBProperties().getUsername());
        assertEquals(FILE_MASTER_KEY, home.getSysConfig().helper().getMasterKey().orElseThrow());
    }

    @Test
    void aMissingSecretFailsStartup() {
        dapr.putSecret("secretstore", "other", Map.of());
        System.setProperty("jf." + DaprSidecarSettings.SECRETS_STORE, "secretstore");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new ArtifactoryHome(homeDir.getAbsolutePath()));
        assertTrue(e.getMessage().contains("Cannot read secret 'artifactory'"), e.getMessage());
    }

    @Test
    void anUnreachableSidecarFailsStartup() {
        daprd.close();
        System.setProperty("jf." + DaprSidecarSettings.SECRETS_STORE, "secretstore");
        System.setProperty("jf." + DaprSidecarSettings.STARTUP_WAIT_SECONDS, "0");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new ArtifactoryHome(homeDir.getAbsolutePath()));
        assertTrue(e.getMessage().contains("not healthy"), e.getMessage());
    }

    @Test
    void wrapIfEnabledReturnsTheBaseConfigWhenOff() {
        SysConfig base = new SysConfig.Builder().withHome(homeDir.getAbsolutePath()).build();

        assertSame(base, DaprSysConfig.wrapIfEnabled(homeDir.getAbsolutePath(), base, Map.of()));
        // SysConfig snapshots the jf.* system properties when it is built
        System.setProperty("jf." + DaprSidecarSettings.SECRETS_STORE, "secretstore");
        dapr.putSecret("secretstore", "artifactory", Map.of());
        SysConfig on = new SysConfig.Builder().withHome(homeDir.getAbsolutePath()).build();
        assertNotSame(on, DaprSysConfig.wrapIfEnabled(homeDir.getAbsolutePath(), on, Map.of()));
    }

    @Test
    void configurationItemsOverrideSystemPropertiesAndFollowChanges() throws Exception {
        dapr.putConfiguration("configstore", "artifactory.search.maxResults", "77");
        dapr.putConfiguration("configstore", "unrelated.key", "ignored");
        System.setProperty("jf." + DaprSidecarSettings.CONFIGURATION_STORE, "configstore");
        System.setProperty("jf." + DaprSidecarSettings.CONFIGURATION_POLL_SECONDS, "1");
        home = new ArtifactoryHome(homeDir.getAbsolutePath());
        Files.writeString(home.getArtifactorySystemPropertiesFile().toPath(),
                "artifactory.search.maxResults=10\nartifactory.search.userQueryLimit=20\n", StandardCharsets.UTF_8);

        home.initArtifactorySystemPropertiesInternal();

        assertEquals(77, ConstantValues.searchMaxResults.getInt(home));
        assertEquals(20, ConstantValues.searchUserQueryLimit.getInt(home), "the file still sets the rest");

        dapr.putConfiguration("configstore", "artifactory.search.userQueryLimit", "30");
        awaitTrue(() -> ConstantValues.searchUserQueryLimit.getInt(home) == 30);
        assertEquals(77, ConstantValues.searchMaxResults.getInt(home));

        dapr.removeConfiguration("configstore", "artifactory.search.maxResults");
        awaitTrue(() -> ConstantValues.searchMaxResults.getInt(home) == 10);
        assertEquals(30, ConstantValues.searchUserQueryLimit.getInt(home));

        // a reload of the file keeps the current overrides and reads the store only through the poll
        long reads = configurationReads();
        home.initArtifactorySystemPropertiesInternal();
        assertEquals(30, ConstantValues.searchUserQueryLimit.getInt(home));
        assertTrue(configurationReads() - reads <= 1, "a reload does not read the store again");
    }

    @Test
    void anUnreadableConfigurationStoreFailsStartup() {
        System.setProperty("jf." + DaprSidecarSettings.CONFIGURATION_STORE, "configstore");
        home = new ArtifactoryHome(homeDir.getAbsolutePath());

        Exception e = assertThrows(RuntimeException.class, () -> home.initArtifactorySystemPropertiesInternal());
        assertTrue(e.getMessage().contains("Cannot read Dapr configuration store 'configstore'"), e.getMessage());
    }

    private long configurationReads() {
        return daprd.requests().stream().filter(r -> r.path().startsWith("/v1.0/configuration/")).count();
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within 15 s");
            }
            Thread.sleep(50);
        }
    }
}
