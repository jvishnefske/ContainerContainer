package org.artifactory.signed.url;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the repoKey/path check of {@link SignedUrlServiceImpl}.
 */
class SignedUrlPathValidationTest {

    @ParameterizedTest
    @ValueSource(strings = {"repo/file", "repo/dir/file.jar", "repo/dir/", "r/a/b/c/d"})
    void acceptsRepoKeyAndPath(String path) {
        assertTrue(SignedUrlServiceImpl.isRepoKeyAndPath(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {"repo", "repo/", "/repo/file", "repo//file", "repo/file//", "/", "//", "repo/dir//x"})
    void rejectsAnythingElse(String path) {
        assertFalse(SignedUrlServiceImpl.isRepoKeyAndPath(path), path);
    }
}
