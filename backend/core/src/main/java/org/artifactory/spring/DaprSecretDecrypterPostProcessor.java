package org.artifactory.spring;

import org.artifactory.dapr.binstore.DaprSecretBinaryProviderConfigDecrypter;
import org.artifactory.dapr.secrets.DaprSecretOverrides;
import org.jfrog.storage.binstore.config.BinaryProviderConfigDecrypter;
import org.springframework.beans.factory.config.BeanPostProcessor;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Fork (S10 of docs/dapr-migration.md): puts the binary store credentials of the Dapr secret in front of the
 * {@code binarystore.xml} decrypter, whichever configuration defined it (binary-store-core's
 * {@code BinariesStoreBeansConfig} by default, {@code StorageServiceConfig} with the storage service). With the Dapr
 * secret store off the stock bean is returned as it is.
 */
public final class DaprSecretDecrypterPostProcessor implements BeanPostProcessor {

    private final Supplier<Optional<DaprSecretOverrides>> secrets;

    public DaprSecretDecrypterPostProcessor(Supplier<Optional<DaprSecretOverrides>> secrets) {
        this.secrets = secrets;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof BinaryProviderConfigDecrypter decrypter
                && !(bean instanceof DaprSecretBinaryProviderConfigDecrypter)) {
            Optional<DaprSecretOverrides> overrides = secrets.get();
            if (overrides.isPresent()) {
                return new DaprSecretBinaryProviderConfigDecrypter(decrypter, overrides.get());
            }
        }
        return bean;
    }
}
