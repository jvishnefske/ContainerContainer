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
import org.artifactory.storage.db.devopsagent.requestlog.service.SearchQueryTokenizer;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code search} parameter of the request-log API, turned into the argument of
 * {@code to_tsquery('simple', ?)}. Oracles: the result is what the documented algorithm gives (a plain character
 * scanner below), and every operand is free of characters that PostgreSQL's tsquery syntax gives a meaning to, so
 * a user's search can never become a malformed query.
 */
class SearchQueryTokenizerFuzzTest {

    @FuzzTest
    void tokenize(byte[] data) {
        if (data.length == 0) {
            return;
        }
        boolean matchAll = (data[0] & 1) == 1;
        String raw = new String(data, 1, data.length - 1, StandardCharsets.UTF_8);

        String query = SearchQueryTokenizer.tokenize(raw, matchAll);

        assertEquals(reference(raw, matchAll), query);
        if (query.isEmpty()) {
            return;
        }
        String operator = matchAll ? "&" : "|";
        for (String operand : query.split(java.util.regex.Pattern.quote(operator), -1)) {
            assertTrue(!operand.isEmpty() && operand.codePoints().noneMatch(SearchQueryTokenizerFuzzTest::special),
                    () -> "operand '" + operand + "' of " + query);
        }
    }

    /**
     * A character tsquery input gives a meaning to: whitespace separates operands (two operands without an operator
     * are a syntax error), {@code & | ! ( ) <} are operators, {@code :} starts weights, {@code '} quotes and a
     * backslash escapes. Each of {@code a<b}, {@code 'a}, {@code a\} and {@code a<U+2003>b} makes
     * {@code to_tsquery('simple', ?)} fail with a syntax error (checked against PostgreSQL 16). NUL cannot be sent
     * to PostgreSQL as text at all.
     */
    private static boolean special(int c) {
        return Character.isWhitespace(c) || c == 0 || "&|!():<'\\".indexOf(c) >= 0;
    }

    /** The documented algorithm, as a scanner: split on separators, drop operator characters and empty tokens. */
    private static String reference(String raw, boolean matchAll) {
        StringBuilder out = new StringBuilder();
        StringBuilder token = new StringBuilder();
        String operator = matchAll ? "&" : "|";
        raw.codePoints().forEach(c -> {
            if (separator(c)) {
                if (!token.isEmpty()) {
                    if (!out.isEmpty()) {
                        out.append(operator);
                    }
                    out.append(token);
                    token.setLength(0);
                }
            } else if (!special(c)) {
                token.appendCodePoint(c);
            }
        });
        if (!token.isEmpty()) {
            if (!out.isEmpty()) {
                out.append(operator);
            }
            out.append(token);
        }
        return out.toString();
    }

    private static boolean separator(int c) {
        return Character.isWhitespace(c) || ",|:;/".indexOf(c) >= 0;
    }
}
