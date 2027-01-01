package org.artifactory.dapr.binstore;

import org.artifactory.dapr.secrets.DaprSecretOverrides;
import org.jfrog.storage.binstore.config.BinaryProviderConfigDecrypter;
import org.jfrog.storage.binstore.config.model.Config;
import org.jfrog.storage.binstore.config.model.Param;
import org.jfrog.storage.binstore.config.model.ProviderMetaData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;

/**
 * Binary store credentials from a Dapr secret (S10): after the stock decrypter has decrypted the master-key encrypted
 * values of {@code binarystore.xml}, every {@code binarystore.<providerId>.<param>} key of the secret sets that
 * parameter of that provider, added when the file does not have it. Values are already plain, so they never go
 * through the master key. Without a secret this is the stock decrypter unchanged.
 */
public final class DaprSecretBinaryProviderConfigDecrypter implements BinaryProviderConfigDecrypter {

    private static final Logger log = LoggerFactory.getLogger(DaprSecretBinaryProviderConfigDecrypter.class);

    private final BinaryProviderConfigDecrypter delegate;
    private final DaprSecretOverrides secrets;

    /** @param secrets the secret overrides, or null when the Dapr secret store is off */
    public DaprSecretBinaryProviderConfigDecrypter(BinaryProviderConfigDecrypter delegate,
            DaprSecretOverrides secrets) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.secrets = secrets;
    }

    @Override
    public void decryptConfig(Config config) {
        delegate.decryptConfig(config);
        if (secrets == null) {
            return;
        }
        for (ProviderMetaData provider : config.getAllProviderMetaDataList()) {
            String id = provider.getId();
            if (id == null) {
                continue;
            }
            Map<String, String> params = secrets.binaryStoreParams(id);
            params.forEach((name, value) -> {
                Param param = provider.getParam(name);
                if (param == null) {
                    provider.addParam(new Param(name, value));
                } else {
                    param.setValue(value);
                }
            });
            if (!params.isEmpty()) {
                log.info("Binary provider '{}': parameter(s) {} from the Dapr secret store", id, params.keySet());
            }
        }
    }
}
