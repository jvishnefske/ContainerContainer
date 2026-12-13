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
import org.artifactory.security.access.embedded.core.EaOutcome;
import org.artifactory.security.access.embedded.core.ScopeGrammar;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code scp} claim of access tokens minted by embedded access. Oracles: parsing never throws; an accepted scope
 * is exactly its tokens joined by spaces (nothing dropped or rewritten) and parses the same again; and a scope can
 * only grant administration through a token that literally is an admin scope.
 */
class ScopeGrammarFuzzTest {

    private static final String SERVICE_ID = "jfrt@01h0000000000000000000000";

    @FuzzTest
    void parse(byte[] data) {
        String scope = new String(data, StandardCharsets.UTF_8);

        EaOutcome<List<ScopeGrammar.ScopeToken>> outcome = ScopeGrammar.standard().parse(scope);
        assertNotNull(outcome);
        if (!(outcome instanceof EaOutcome.Ok<List<ScopeGrammar.ScopeToken>> ok)) {
            return;
        }
        List<ScopeGrammar.ScopeToken> tokens = ok.value();
        assertFalse(tokens.isEmpty());
        for (ScopeGrammar.ScopeToken token : tokens) {
            assertFalse(token.text().isEmpty());
            assertFalse(token.text().contains(ScopeGrammar.DELIMITER), token.text());
            assertEquals(token.adminOnly(), token instanceof ScopeGrammar.Admin, token.text());
        }
        assertEquals(scope, ScopeGrammar.format(tokens), "scope does not round-trip");
        assertEquals(outcome, ScopeGrammar.standard().parse(ScopeGrammar.format(tokens)));
        if (ScopeGrammar.grantsAdmin(tokens, SERVICE_ID)) {
            assertTrue(tokens.stream().map(ScopeGrammar.ScopeToken::text).anyMatch(
                    text -> text.equals("applied-permissions/admin") || text.equals(SERVICE_ID + ":admin")),
                    () -> "admin granted by " + scope);
        }
    }
}
