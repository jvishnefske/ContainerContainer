package org.artifactory.dapr.binstore;

import org.artifactory.dapr.secrets.DaprSecretOverrides;
import org.jfrog.storage.binstore.config.model.Config;
import org.jfrog.storage.binstore.config.model.Param;
import org.jfrog.storage.binstore.config.model.ProviderMetaData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** D6: binary provider credentials from the Dapr secret, after the stock master-key decryption. */
class DaprSecretBinaryProviderConfigDecrypterTest {

    private final List<String> calls = new ArrayList<>();

    private Config config() {
        ProviderMetaData s3 = new ProviderMetaData("s3-storage-v3", "s3-storage-v3");
        s3.addParam(new Param("identity", "file-identity"));
        s3.addParam(new Param("credential", "JE2...encrypted"));
        ProviderMetaData fs = new ProviderMetaData("file-system", "file-system");
        ProviderMetaData anonymous = new ProviderMetaData(null, "retry");
        Config config = new Config();
        config.setProviderMetaDatas(new ArrayList<>(List.of(s3, fs, anonymous)));
        return config;
    }

    private static String param(Config config, String provider, String name) {
        return config.getAllProviderMetaDataList().stream().filter(p -> provider.equals(p.getId())).findFirst()
                .orElseThrow().getParamValue(name);
    }

    @Test
    void secretParamsReplaceAndAddAfterTheStockDecrypter() {
        DaprSecretOverrides secrets = new DaprSecretOverrides(Map.of(
                "binarystore.s3-storage-v3.credential", "plain-credential",
                "binarystore.s3-storage-v3.bucketName", "bucket",
                "shared.security.masterKey", "unrelated"));
        Config config = config();

        new DaprSecretBinaryProviderConfigDecrypter(c -> {
            calls.add("stock");
            // the stock decrypter runs first: its output is what the secret then overrides
            assertThat(param(c, "s3-storage-v3", "credential")).isEqualTo("JE2...encrypted");
        }, secrets).decryptConfig(config);

        assertThat(calls).containsExactly("stock");
        assertThat(param(config, "s3-storage-v3", "credential")).isEqualTo("plain-credential");
        assertThat(param(config, "s3-storage-v3", "bucketName")).isEqualTo("bucket");
        assertThat(param(config, "s3-storage-v3", "identity")).isEqualTo("file-identity");
        assertThat(param(config, "file-system", "credential")).isNull();
    }

    @Test
    void withoutASecretItIsTheStockDecrypter() {
        Config config = config();

        new DaprSecretBinaryProviderConfigDecrypter(c -> calls.add("stock"), null).decryptConfig(config);

        assertThat(calls).containsExactly("stock");
        assertThat(param(config, "s3-storage-v3", "credential")).isEqualTo("JE2...encrypted");
    }
}
