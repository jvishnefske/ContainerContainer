/*
 * Copyright (C) 2026 the fork authors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.artifactory.fuzz;

import com.code_intelligence.jazzer.junit.FuzzTest;
import org.artifactory.api.version.ArtifactoryVersioning;
import org.artifactory.exception.DocumentBuildException;
import org.artifactory.version.VersionParser;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The versioning document fetched over the network by the version-info service. Oracles: only the documented
 * failures ({@link DocumentBuildException} for malformed XML, {@link IllegalArgumentException} or "No version is
 * defined" for a document without both versions); no other exception, no stack overflow or entity blow-up, and no
 * external entity or DTD is ever fetched (Jazzer's SSRF and file sanitizers report any connection or file access).
 */
class VersionParserFuzzTest {

    @FuzzTest
    void parse(byte[] data) {
        String xml = new String(data, StandardCharsets.UTF_8);
        ArtifactoryVersioning versioning;
        try {
            versioning = VersionParser.parse(xml);
        } catch (DocumentBuildException | IllegalArgumentException e) {
            return;
        } catch (RuntimeException e) {
            assertEquals(RuntimeException.class, e.getClass(), () -> "unexpected " + e);
            assertEquals("No version is defined", e.getMessage());
            return;
        }
        assertNotNull(versioning.getLatest());
        assertNotNull(versioning.getRelease());
    }
}
