package org.artifactory.storage.db.devopsagent.requestlog.service;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;

/**
 * Locks the documented tokeniser contract byte-for-byte (api-documentation-v1.md §8.2).
 */
public class SearchQueryTokenizerTest {

    @DataProvider(name = "orMode")
    public Object[][] orCases() {
        return new Object[][]{
                {"npm registry", "npm|registry"},
                {"abc-123", "abc-123"},
                {"404, /api/repos", "404|api|repos"},
                {"/axios", "axios"},
                {"registry.npmjs.org/axios", "registry.npmjs.org|axios"},
                {"foo,bar|baz:qux;quux", "foo|bar|baz|qux|quux"},
                {"& | ! ( )", ""},
                {"a&b|c!(d)", "ab|cd"},
                {"oneToken", "oneToken"},
                {"", ""},
                {null, ""},
                {"   ", ""},
                // Each of these used to reach to_tsquery as a syntax error (found by SearchQueryTokenizerFuzzTest).
                {"a<b", "ab"},
                {"'quoted", "quoted"},
                {"it's", "its"},
                {"trailing\\", "trailing"},
                {"em\u2003space", "em|space"},
                {"\u3000", ""},
                // PostgreSQL rejects a text parameter holding NUL (checked against the fuzz corpus on PostgreSQL 16).
                {"nul\u0000byte", "nulbyte"},
                {"\u0000", ""},
        };
    }

    @DataProvider(name = "andMode")
    public Object[][] andCases() {
        return new Object[][]{
                {"npm registry", "npm&registry"},
                {"api repositories", "api&repositories"},
                {"axios/1.0.0", "axios&1.0.0"},
                {"single", "single"},
                {"", ""},
        };
    }

    @Test(dataProvider = "orMode")
    public void tokenizeOrMode(String input, String expected) {
        assertEquals(SearchQueryTokenizer.tokenize(input, false), expected);
    }

    @Test(dataProvider = "andMode")
    public void tokenizeAndMode(String input, String expected) {
        assertEquals(SearchQueryTokenizer.tokenize(input, true), expected);
    }
}
