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
import org.artifactory.storage.db.devopsagent.errorcatalog.model.ErrorCatalogTsquery;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code search} parameter of the error-catalog API, turned into the argument of
 * {@code to_tsquery('english', ?)}. Oracles: the terms are what the documented algorithm gives (a plain character
 * scanner below); no term carries a character that PostgreSQL's tsquery syntax gives a meaning to; the argument is
 * null exactly when there are no terms and otherwise splits back into the same terms.
 */
class ErrorCatalogTsqueryFuzzTest {

    @FuzzTest
    void build(byte[] data) {
        if (data.length == 0) {
            return;
        }
        boolean matchAll = (data[0] & 1) == 1;
        String raw = new String(data, 1, data.length - 1, StandardCharsets.UTF_8);

        List<String> terms = ErrorCatalogTsquery.terms(raw);
        String query = ErrorCatalogTsquery.join(terms, matchAll);

        assertEquals(reference(raw), terms);
        for (String term : terms) {
            assertTrue(!term.isEmpty() && term.codePoints().noneMatch(ErrorCatalogTsqueryFuzzTest::special),
                    () -> "term '" + term + "' of " + terms);
        }
        if (terms.isEmpty()) {
            assertNull(query);
            return;
        }
        assertEquals(terms, Arrays.asList(query.split(matchAll ? " & " : " \\| ", -1)));
    }

    /**
     * A character tsquery input gives a meaning to: whitespace separates operands (two operands without an operator
     * are a syntax error), {@code & | ! ( ) <} are operators ({@code >} closes {@code <->}), {@code :} and {@code *}
     * mark weights and prefixes, {@code '} quotes and a backslash escapes. Each of {@code it's}, {@code a\} and
     * {@code a<U+2003>b} makes {@code to_tsquery('english', ?)} fail with a syntax error (checked against PostgreSQL
     * 16). NUL cannot be sent to PostgreSQL as text at all.
     */
    private static boolean special(int c) {
        return Character.isWhitespace(c) || c == 0 || "&|!():*<>'\\".indexOf(c) >= 0;
    }

    /** The documented algorithm, as a scanner: split on whitespace, drop metacharacters and empty terms. */
    private static List<String> reference(String raw) {
        List<String> out = new ArrayList<>();
        StringBuilder term = new StringBuilder();
        raw.codePoints().forEach(c -> {
            if (Character.isWhitespace(c)) {
                if (!term.isEmpty()) {
                    out.add(term.toString());
                    term.setLength(0);
                }
            } else if (!special(c)) {
                term.appendCodePoint(c);
            }
        });
        if (!term.isEmpty()) {
            out.add(term.toString());
        }
        return out;
    }
}
