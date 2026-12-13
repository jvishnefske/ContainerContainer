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
import org.artifactory.aql.AqlParserException;
import org.artifactory.storage.db.aql.parser.AqlParser;
import org.artifactory.storage.db.aql.parser.ParserElementResultContainer;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AQL, the query language of {@code POST /api/search/aql}: any authenticated user can send a query. The parser must
 * answer every text with a parse result or {@link AqlParserException}; any other exception, a stack overflow or a
 * hang is a bug.
 */
class AqlParserFuzzTest {

    /** The parser holds no state, so one instance serves every input, as in production. */
    private static final AqlParser PARSER = new AqlParser();

    @FuzzTest
    void parse(byte[] data) {
        String query = new String(data, StandardCharsets.UTF_8);
        ParserElementResultContainer result;
        try {
            result = PARSER.parse(query);
        } catch (AqlParserException e) {
            assertNotNull(e.getMessage());
            return;
        }
        assertNotNull(result);
        assertTrue(result.getQueryRemainder() == null || result.getQueryRemainder().isBlank(),
                "accepted with an unparsed remainder");
        assertFalse(result.getAll().isEmpty(), "accepted query without elements");
    }
}
