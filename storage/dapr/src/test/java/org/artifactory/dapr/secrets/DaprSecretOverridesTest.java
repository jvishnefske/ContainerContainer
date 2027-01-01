package org.artifactory.dapr.secrets;

import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.InMemoryDaprClient;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D6: one Dapr secret carries system.yaml keys and binary provider parameters. */
class DaprSecretOverridesTest {

    @Test
    void loadsTheSecretAndAnswersByKey() {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        dapr.putSecret("secretstore", "artifactory", Map.of("shared.security.masterKey", "mk",
                "binarystore.s3.credential", "c"));

        DaprSecretOverrides secrets = DaprSecretOverrides.load(dapr, "secretstore", "artifactory");

        assertThat(secrets.get("shared.security.masterKey")).contains("mk");
        assertThat(secrets.get("shared.database.password")).isEmpty();
        assertThat(secrets.keys()).containsExactly("binarystore.s3.credential", "shared.security.masterKey");
    }

    @Test
    void aMissingSecretFailsNamingStoreAndSecret() {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        dapr.putSecret("secretstore", "other", Map.of());

        assertThatThrownBy(() -> DaprSecretOverrides.load(dapr, "secretstore", "artifactory"))
                .isInstanceOf(DaprException.class)
                .hasMessageContaining("'artifactory'")
                .hasMessageContaining("'secretstore'")
                .hasMessageContaining("not found");
    }

    @Test
    void binaryStoreParamsArePerProvider() {
        DaprSecretOverrides secrets = new DaprSecretOverrides(Map.of(
                "binarystore.s3-storage-v3.identity", "id",
                "binarystore.s3-storage-v3.credential", "cred",
                "binarystore.s3-storage-v3.", "ignored: no parameter name",
                "binarystore.s3.credential", "other provider",
                "shared.database.password", "not a binary store key"));

        assertThat(secrets.binaryStoreParams("s3-storage-v3"))
                .containsExactlyEntriesOf(new java.util.TreeMap<>(Map.of("credential", "cred", "identity", "id")));
        assertThat(secrets.binaryStoreParams("file-system")).isEmpty();
    }
}
