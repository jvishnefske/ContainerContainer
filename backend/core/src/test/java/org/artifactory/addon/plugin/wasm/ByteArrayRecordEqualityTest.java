/*
 * Artifactory is a binaries repository manager.
 * Copyright (C) 2019 JFrog Ltd.
 * Modifications copyright (C) 2026 the fork authors.
 *
 * Artifactory is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */


package org.artifactory.addon.plugin.wasm;

import org.artifactory.addon.plugin.groovy.ExecutionHook;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Records with a {@code byte[]} component compare, hash and print by the bytes' content.
 */
class ByteArrayRecordEqualityTest {

    private static final Map<String, List<String>> HEADERS = Map.of("content-type", List.of("text/plain"));

    @Test
    void exitedComparesStdoutContent() {
        StepOutput.Exited first = new StepOutput.Exited(new byte[]{1, 2, 3});
        StepOutput.Exited second = new StepOutput.Exited(new byte[]{1, 2, 3});
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, new StepOutput.Exited(new byte[]{1, 2}));
        assertEquals("Exited[stdout=3 bytes]", first.toString());
    }

    @Test
    void httpGetComparesBodyContent() {
        EffectResult.HttpGet first = new EffectResult.HttpGet(true, 200, HEADERS, new byte[]{7}, "");
        EffectResult.HttpGet second = new EffectResult.HttpGet(true, 200, HEADERS, new byte[]{7}, "");
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, new EffectResult.HttpGet(true, 200, HEADERS, new byte[]{8}, ""));
        assertNotEquals(first, EffectResult.HttpGet.failed("timeout"));
        assertTrue(first.toString().contains("body=1 bytes"), first.toString());
    }

    @Test
    void cappedComparesBytesContent() {
        HostEffects.Capped first = new HostEffects.Capped(new byte[]{4, 5}, false);
        HostEffects.Capped second = new HostEffects.Capped(new byte[]{4, 5}, false);
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, new HostEffects.Capped(new byte[]{4, 5}, true));
        assertEquals("Capped[bytes=2, overflowed=false]", first.toString());
    }

    @Test
    void responseComparesBodyContent() {
        ExecutionHook.Response first = new ExecutionHook.Response(201, HEADERS, new byte[]{9, 9});
        ExecutionHook.Response second = new ExecutionHook.Response(201, HEADERS, new byte[]{9, 9});
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, new ExecutionHook.Response(202, HEADERS, new byte[]{9, 9}));
        assertTrue(first.toString().contains("body=2 bytes"), first.toString());
    }
}
