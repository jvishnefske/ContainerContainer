package org.artifactory.dapr;

import org.artifactory.dapr.config.DaprConfigurationOverrides;
import org.artifactory.dapr.secrets.DaprSecretOverrides;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * D6 against a real daprd: secrets from components/local's secretstores.local.file (multiValued) and system property
 * overrides from components/redis's configuration.redis, with the same answers the fake gives.
 */
class DaprSecretsConfigurationIT {

    private static final String SECRETS = """
            {"artifactory": {"shared.security.masterKey": "0123456789abcdef0123456789abcdef",
                             "shared.database.password": "db pass",
                             "binarystore.s3-storage-v3.credential": "s3 secret"},
             "plain": "single"}""";

    private static RedisServer redis;
    private static Daprd daprd;
    private static HttpDaprClient client;

    @BeforeAll
    static void start() throws Exception {
        redis = RedisServer.start();
        daprd = Daprd.start(0, SECRETS, redis.port());
        client = new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(5));
    }

    @AfterAll
    static void stop() throws InterruptedException {
        if (daprd != null) {
            daprd.close();
        }
        if (redis != null) {
            redis.close();
        }
    }

    @Test
    void aMultiValuedSecretAnswersAllItsKeys() {
        DaprSecretOverrides secrets = DaprSecretOverrides.load(client, "secretstore", "artifactory");

        assertThat(secrets.keys()).containsExactly("binarystore.s3-storage-v3.credential",
                "shared.database.password", "shared.security.masterKey");
        assertThat(secrets.get("shared.database.password")).contains("db pass");
        assertThat(secrets.binaryStoreParams("s3-storage-v3")).containsExactlyEntriesOf(
                Map.of("credential", "s3 secret"));
        assertThat(client.getSecret("secretstore", "plain")).containsExactlyEntriesOf(Map.of("plain", "single"));
    }

    @Test
    void absentSecretAndStoreFailAsTheFakeDoes() {
        assertThatThrownBy(() -> client.getSecret("secretstore", "missing"))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(500))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode()).isEqualTo("ERR_SECRET_GET"));
        assertThatThrownBy(() -> client.getSecret("nostore", "artifactory"))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(401))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode())
                        .isEqualTo("ERR_SECRET_STORE_NOT_FOUND"));
        assertThatThrownBy(() -> client.getConfiguration("nostore", List.of("a")))
                .isInstanceOf(DaprException.class)
                .satisfies(e -> assertThat(((DaprException) e).getStatus()).isEqualTo(400))
                .satisfies(e -> assertThat(((DaprException) e).getErrorCode())
                        .isEqualTo("ERR_CONFIGURATION_STORE_NOT_FOUND"));
    }

    @Test
    void configurationOverridesFollowRedis() throws Exception {
        redis.set("artifactory.search.maxResults", "77||1");
        redis.set("feature.other", "not a system property");
        List<Map<String, String>> changes = new CopyOnWriteArrayList<>();
        try (DaprConfigurationOverrides overrides = new DaprConfigurationOverrides(client, "configstore",
                changes::add)) {
            assertThat(overrides.load()).containsExactlyEntriesOf(Map.of("artifactory.search.maxResults", "77"));
            assertThat(client.getConfiguration("configstore", List.of("artifactory.search.maxResults", "absent")))
                    .containsExactlyEntriesOf(Map.of("artifactory.search.maxResults", "77"));

            assertThat(overrides.poll()).isFalse();
            redis.set("artifactory.search.maxResults", "500");
            redis.set("artifactory.bintray.ui.hideUploads", "true");
            assertThat(overrides.poll()).isTrue();
            redis.del("artifactory.search.maxResults");
            assertThat(overrides.poll()).isTrue();
        } finally {
            redis.del("artifactory.bintray.ui.hideUploads");
            redis.del("feature.other");
        }
        assertThat(changes).containsExactly(
                Map.of("artifactory.search.maxResults", "500", "artifactory.bintray.ui.hideUploads", "true"),
                Map.of("artifactory.bintray.ui.hideUploads", "true"));
    }
}
