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
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.addon.plugin.wasm.ManifestParser;
import org.artifactory.addon.plugin.wasm.WasmManifest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code <plugin>.wasm.yaml} manifest of a WASM plugin. {@link ManifestParser#parse} must answer every text with
 * {@code Valid} or {@code Invalid} (never an exception, a hang or an overflowing stack), and a {@code Valid} manifest
 * must satisfy every rule the parser documents.
 */
class ManifestParserFuzzTest {

    private static final Pattern REALM_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern EXECUTION_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    private static final String LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final Pattern HOST = Pattern.compile(LABEL + "(?:\\." + LABEL + ")*");
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "DELETE");
    private static final ObjectMapper STRICT = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    @FuzzTest
    void parse(byte[] data) throws IOException {
        String text = new String(data, StandardCharsets.UTF_8);

        ManifestParser.Result result = ManifestParser.parse(text);
        assertNotNull(result);
        if (result instanceof ManifestParser.Invalid invalid) {
            assertNotNull(invalid.reason());
            return;
        }
        WasmManifest manifest = ((ManifestParser.Valid) result).manifest();
        assertFalse(manifest.realms().isEmpty() && manifest.executions().isEmpty());

        Set<String> realms = new HashSet<>();
        for (WasmManifest.RealmDecl realm : manifest.realms()) {
            assertTrue(REALM_NAME.matcher(realm.name()).matches(), realm.name());
            assertTrue(realms.add(realm.name()), "realm twice: " + realm.name());
            assertFalse(realm.hooks().isEmpty());
        }
        Set<String> executions = new HashSet<>();
        for (WasmManifest.ExecutionDecl execution : manifest.executions()) {
            assertTrue(EXECUTION_NAME.matcher(execution.name()).matches(), execution.name());
            assertTrue(executions.add(execution.name()), "execution twice: " + execution.name());
            assertTrue(METHODS.contains(execution.httpMethod()), execution.httpMethod());
            execution.users().forEach(user -> assertFalse(user.isEmpty()));
            execution.groups().forEach(group -> assertFalse(group.isEmpty()));
        }
        for (WasmManifest.AllowedHost host : manifest.httpHosts()) {
            assertTrue(host.host().length() <= 260 && HOST.matcher(host.host()).matches(), host.host());
            assertTrue(host.port() >= 1 && host.port() <= 65535, () -> host.host() + ":" + host.port());
        }
        // The config is embedded verbatim in every envelope, so it must be exactly one strict JSON value.
        assertNotNull(STRICT.readTree(manifest.config().json()));
        assertEquals(result, ManifestParser.parse(text), "parse is not deterministic");
    }
}
