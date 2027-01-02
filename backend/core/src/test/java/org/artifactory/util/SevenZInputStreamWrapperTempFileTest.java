package org.artifactory.util;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Without an Artifactory home, a 7z archive is staged in a temp file only its owner can read or write. */
class SevenZInputStreamWrapperTempFileTest {

    @Test
    void theFallbackTempFileIsOwnerOnly() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        File file = SevenZInputStreamWrapper.createPrivateTempFile();
        try {
            assertThat(java.nio.file.Files.getPosixFilePermissions(file.toPath()))
                    .isEqualTo(EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            assertThat(file.getName()).endsWith(".7z");
        } finally {
            java.nio.file.Files.deleteIfExists(file.toPath());
        }
    }

    @Test
    void readsAnArchiveWithoutAnArtifactoryHome(@TempDir Path dir) throws IOException {
        byte[] content = "seven".getBytes(StandardCharsets.UTF_8);
        File archive = dir.resolve("a.7z").toFile();
        try (SevenZOutputFile out = new SevenZOutputFile(archive)) {
            SevenZArchiveEntry entry = new SevenZArchiveEntry();
            entry.setName("entry.txt");
            entry.setSize(content.length);
            out.putArchiveEntry(entry);
            out.write(content);
            out.closeArchiveEntry();
        }

        byte[] bytes = java.nio.file.Files.readAllBytes(archive.toPath());
        try (SevenZInputStreamWrapper in = new SevenZInputStreamWrapper(new ByteArrayInputStream(bytes))) {
            assertThat(in.getNextEntry().getName()).isEqualTo("entry.txt");
            byte[] read = new byte[content.length];
            assertThat(in.read(read)).isEqualTo(content.length);
            assertThat(read).isEqualTo(content);
        }
    }
}
