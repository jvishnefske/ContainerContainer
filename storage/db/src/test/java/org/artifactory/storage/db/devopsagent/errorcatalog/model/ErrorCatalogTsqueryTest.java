package org.artifactory.storage.db.devopsagent.errorcatalog.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The quote, backslash, NUL and Unicode-space rows each made {@code to_tsquery('english', ?)} fail before these
 * characters were handled (checked on PostgreSQL 16).
 */
class ErrorCatalogTsqueryTest {

    @Test
    void plainWordsAreJoinedWithTheOperator() {
        assertEquals("checksum & mismatch", ErrorCatalogTsquery.join(ErrorCatalogTsquery.terms("checksum mismatch"),
                true));
        assertEquals("checksum | mismatch", ErrorCatalogTsquery.join(ErrorCatalogTsquery.terms(" checksum\tmismatch "),
                false));
    }

    @Test
    void singleQuoteIsStripped() {
        assertEquals(List.of("its", "Bobs"), ErrorCatalogTsquery.terms("it's 'Bob's'"));
    }

    @Test
    void backslashIsStripped() {
        assertEquals(List.of("CWindows", "path"), ErrorCatalogTsquery.terms("C:\\Windows path\\"));
    }

    @Test
    void nulIsStripped() {
        assertEquals(List.of("checksum", "mismatch"), ErrorCatalogTsquery.terms("check\u0000sum \u0000mismatch"));
    }

    @Test
    void unicodeWhitespaceSeparatesTerms() {
        assertEquals(List.of("a", "b", "c", "d", "e", "f"),
                ErrorCatalogTsquery.terms("a\u2003b\u3000c\u2028d\u1680e\u205Ff"));
    }

    @Test
    void emptyNullAndMetacharacterOnlyInputHaveNoTerms() {
        assertEquals(List.of(), ErrorCatalogTsquery.terms(null));
        assertEquals(List.of(), ErrorCatalogTsquery.terms(""));
        assertEquals(List.of(), ErrorCatalogTsquery.terms(" \u2003 "));
        assertEquals(List.of(), ErrorCatalogTsquery.terms(new String(ErrorCatalogTsquery.metacharacters())));
        assertEquals(List.of(), ErrorCatalogTsquery.terms("' \\ \u0000 :* <> !() &|"));
        assertNull(ErrorCatalogTsquery.join(List.of(), true));
    }
}
