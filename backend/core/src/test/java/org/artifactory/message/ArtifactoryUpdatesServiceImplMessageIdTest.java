package org.artifactory.message;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The id of an updates message is the URL-safe, unpadded Base64 of the SHA-256 of its body. */
class ArtifactoryUpdatesServiceImplMessageIdTest {

    @Test
    void idOfABody() {
        assertThat(ArtifactoryUpdatesServiceImpl.messageId("hello"))
                .isEqualTo("LPJNul-wow4m6DsqxbninhsWHlwfp0JecwQzYpOLmCQ");
    }

    @Test
    void differentBodiesGetDifferentIds() {
        assertThat(ArtifactoryUpdatesServiceImpl.messageId("hello"))
                .isNotEqualTo(ArtifactoryUpdatesServiceImpl.messageId("hello!"))
                .doesNotContain("=", "+", "/");
    }
}
