package org.artifactory.checksum;

import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ChecksumType#hexDigest} gives the values stored before it existed (repo_path_checksum, props_md5, long lock
 * keys), so existing rows keep matching.
 */
class ChecksumTypeHexDigestTest {

    private static final byte[] PATH = "libs-release/org/acme/acme-1.0.jar".getBytes(StandardCharsets.UTF_8);

    @Test
    void knownVectors() {
        byte[] abc = "abc".getBytes(StandardCharsets.UTF_8);
        assertThat(ChecksumType.sha1.hexDigest(abc)).isEqualTo("a9993e364706816aba3e25717850c26c9cd0d89d");
        assertThat(ChecksumType.md5.hexDigest(abc)).isEqualTo("900150983cd24fb0d6963f7d28e17f72");
        assertThat(ChecksumType.sha256.hexDigest(abc))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void sameAsTheCommonsCodecValuesStoredSoFar() {
        assertThat(ChecksumType.sha1.hexDigest(PATH)).isEqualTo(DigestUtils.sha1Hex(PATH));
        assertThat(ChecksumType.md5.hexDigest(PATH)).isEqualTo(DigestUtils.md5Hex(PATH));
    }

    @Test
    void lengthMatchesTheType() {
        for (ChecksumType type : ChecksumType.values()) {
            String digest = type.hexDigest(PATH);
            assertThat(digest).hasSize(type.length());
            assertThat(type.isValid(digest)).isTrue();
        }
    }
}
