package org.artifactory.spring;

import org.artifactory.dapr.binstore.DaprSecretBinaryProviderConfigDecrypter;
import org.artifactory.dapr.secrets.DaprSecretOverrides;
import org.jfrog.storage.binstore.config.BinaryProviderConfigDecrypter;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

/** D6: the binarystore.xml decrypter bean gets the Dapr secret in front only when the secret store is on. */
class DaprSecretDecrypterPostProcessorTest {

    private final BinaryProviderConfigDecrypter stock = config -> { };
    private final DaprSecretOverrides secrets = new DaprSecretOverrides(Map.of("binarystore.s3.credential", "c"));

    @Test
    void wrapsTheDecrypterWhenTheSecretStoreIsOn() {
        DaprSecretDecrypterPostProcessor processor = new DaprSecretDecrypterPostProcessor(() -> Optional.of(secrets));

        Object wrapped = processor.postProcessAfterInitialization(stock, "binaryProviderConfigDecrypter");

        assertInstanceOf(DaprSecretBinaryProviderConfigDecrypter.class, wrapped);
        assertSame(wrapped, processor.postProcessAfterInitialization(wrapped, "again"), "never wrapped twice");
    }

    @Test
    void leavesEverythingAloneWhenTheSecretStoreIsOff() {
        DaprSecretDecrypterPostProcessor processor = new DaprSecretDecrypterPostProcessor(Optional::empty);
        Object other = new Object();

        assertSame(stock, processor.postProcessAfterInitialization(stock, "binaryProviderConfigDecrypter"));
        assertSame(other, processor.postProcessAfterInitialization(other, "other"));
    }
}
