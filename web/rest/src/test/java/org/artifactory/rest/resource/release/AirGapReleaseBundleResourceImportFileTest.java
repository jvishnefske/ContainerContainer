package org.artifactory.rest.resource.release;

import org.artifactory.exception.http.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An air-gap import names a file directly in the import directory, and nothing else on disk. */
class AirGapReleaseBundleResourceImportFileTest {

    @TempDir
    Path importDir;

    @Test
    void aPlainFileNameResolvesInTheImportDirectory() {
        File file = AirGapReleaseBundleResource.resolveImportFile("bundle-1.0.zip", importDir.toFile());

        assertThat(file.toPath()).isEqualTo(importDir.toAbsolutePath().normalize().resolve("bundle-1.0.zip"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "../bundle.zip", "sub/bundle.zip", "./bundle.zip", "sub/../bundle.zip",
            "/etc/passwd", "..", ".", "bundle\0.zip"})
    void anythingElseIsRefused(String name) {
        File dir = importDir.toFile();

        assertThatThrownBy(() -> AirGapReleaseBundleResource.resolveImportFile(name, dir))
                .isInstanceOf(BadRequestException.class);
    }
}
