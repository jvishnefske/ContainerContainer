package org.artifactory.storage.db.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DialectSqlTest {

    private static final Pattern CREATE_TABLE =
            Pattern.compile("CREATE\\s+(?:UNLOGGED\\s+)?TABLE\\s+(\\w+)", Pattern.CASE_INSENSITIVE);

    private static final DialectSql.ResourceReader NO_INCLUDES = resource -> {
        throw new AssertionError("unexpected include of " + resource);
    };

    @Test
    void sharedLinesGoToEveryDatabaseAndBlocksOnlyToTheNamedOnes() throws IOException {
        String source = """
                CREATE TABLE t (
                --#if derby postgresql
                  id BIGINT NOT NULL,
                --#endif
                --#if oracle
                  id NUMBER(19, 0) NOT NULL,
                --#endif
                  CONSTRAINT t_pk PRIMARY KEY (id)
                );
                """;
        assertEquals("CREATE TABLE t (\n  id BIGINT NOT NULL,\n  CONSTRAINT t_pk PRIMARY KEY (id)\n);\n",
                DialectSql.render(source, "postgresql", NO_INCLUDES));
        assertEquals("CREATE TABLE t (\n  id NUMBER(19, 0) NOT NULL,\n  CONSTRAINT t_pk PRIMARY KEY (id)\n);\n",
                DialectSql.render(source, "oracle", NO_INCLUDES));
        assertEquals("CREATE TABLE t (\n  CONSTRAINT t_pk PRIMARY KEY (id)\n);\n",
                DialectSql.render(source, "mysql", NO_INCLUDES));
    }

    @Test
    void anIncludeIsReplacedByTheConversionScriptOfTheDatabase() throws IOException {
        Map<String, String> scripts = new HashMap<>();
        scripts.put("/conversion/derby/derby_v1_t.sql", "CREATE TABLE t (id BIGINT);");
        String source = """
                --#include conversion/{db}/{db}_v1_t.sql
                --#if oracle
                --#include conversion/{db}/{db}_v2_u.sql
                --#endif
                """;
        assertEquals("CREATE TABLE t (id BIGINT);\n", DialectSql.render(source, "derby", scripts::get));
    }

    @Test
    void anIncludeMustNameAConversionScript() {
        assertMalformed("--#include conversion/{db}/../../secret.sql", "Line 1: includes name a conversion script");
        assertMalformed("--#include ddl/schema.sql", "Line 1: includes name a conversion script");
    }

    @Test
    void malformedDirectivesAreRejected() {
        assertMalformed("--#if derby\n--#if oracle\n--#endif", "Line 2: --#if blocks do not nest");
        assertMalformed("SELECT 1;\n--#endif", "Line 2: --#endif without --#if");
        assertMalformed("--#if derby\nSELECT 1;", "Line 2: --#if without --#endif");
        assertMalformed("--#if derby db2\n--#endif", "Line 1: unknown database 'db2'");
        assertMalformed("--#ifdef derby", "Line 1: unknown directive '--#ifdef derby'");
    }

    @Test
    void anUnknownDatabaseCannotBeRendered() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> DialectSql.render("SELECT 1;", "db2", NO_INCLUDES));
        assertEquals("Unknown database: 'db2'", e.getMessage());
    }

    @Test
    void aMissingResourceIsReported() {
        IOException e = assertThrows(IOException.class, () -> DialectSql.readResource("/ddl/missing.sql"));
        assertEquals("SQL resource not found at: '/ddl/missing.sql'", e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"derby", "mssql", "mysql", "oracle", "postgresql"})
    void theArtifactorySchemaRendersForEveryDatabase(String dialect) throws IOException {
        String sql = renderSchema(dialect);
        assertFalse(sql.contains("--#"), "every directive is resolved");
        assertTrue(sql.contains("CREATE TABLE remote_repo_stats_hourly"), "included conversion scripts are expanded");
        assertEquals(dialect.equals("oracle"), sql.contains("VARCHAR2("), "only Oracle gets VARCHAR2 columns");
    }

    @Test
    void everyDatabaseGetsTheSameTables() throws IOException {
        Set<String> derby = tables(renderSchema("derby"));
        assertTrue(derby.size() > 70, "the schema has its tables: " + derby);
        for (String dialect : DialectSql.DIALECTS) {
            assertEquals(derby, tables(renderSchema(dialect)), dialect);
        }
    }

    private static String renderSchema(String dialect) throws IOException {
        return DialectSql.render(DialectSql.readResource(DialectSql.ARTIFACTORY_SCHEMA), dialect,
                DialectSql::readResource);
    }

    private static Set<String> tables(String sql) {
        Set<String> names = new TreeSet<>();
        Matcher m = CREATE_TABLE.matcher(sql.replaceAll("--[^\\n]*", ""));
        while (m.find()) {
            names.add(m.group(1).toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private static void assertMalformed(String source, String message) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> DialectSql.render(source, "derby", NO_INCLUDES));
        assertTrue(e.getMessage().startsWith(message), e.getMessage());
    }
}
