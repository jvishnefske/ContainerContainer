package org.artifactory.storage.db.util;

import org.jfrog.common.ResourceUtils;
import org.jfrog.storage.DbType;
import org.jfrog.storage.util.DbUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Renders a SQL resource written once for every supported database into the statements of one database.
 * <p>
 * A source file holds the statements that every database shares once, and marks the rest with directives that sit
 * on their own line:
 * <ul>
 *     <li>{@code --#if derby oracle} starts lines that only the named databases get, up to the next
 *     {@code --#endif}. Blocks do not nest.</li>
 *     <li>{@code --#include conversion/{db}/{db}_v250_create_x_table.sql} puts the named conversion script of the
 *     database in its place, for a table whose fresh-install definition is the script that first created it.</li>
 * </ul>
 * The directives are SQL comments, so the source stays readable as SQL. Any other line starting with {@code --#}
 * is an error, so that a misspelt directive cannot silently change a schema.
 */
public final class DialectSql {

    /**
     * The schema of a fresh Artifactory database.
     */
    public static final String ARTIFACTORY_SCHEMA = "/ddl/schema.sql";

    static final Set<String> DIALECTS = Set.of("derby", "mssql", "mysql", "oracle", "postgresql");

    private static final String DIRECTIVE = "--#";
    private static final String IF = "--#if ";
    private static final String ENDIF = "--#endif";
    private static final String INCLUDE = "--#include ";
    private static final String DB = "{db}";
    private static final Pattern INCLUDE_PATH = Pattern.compile("conversion/\\{db}/\\{db}_[a-z0-9_]+\\.sql");
    private static final Pattern WORDS = Pattern.compile(" +");

    /**
     * Reads a classpath resource as UTF-8 text.
     */
    @FunctionalInterface
    interface ResourceReader {
        String read(String resource) throws IOException;
    }

    private DialectSql() {
    }

    /**
     * Opens {@code resource} rendered for {@code dbType}, ready for statement execution.
     *
     * @throws IOException if the resource or a script it includes is missing
     */
    public static InputStream open(String resource, DbType dbType) throws IOException {
        String dialect = DbUtils.getDbTypeNameForSqlResources(dbType);
        String sql = render(readResource(resource), dialect, DialectSql::readResource);
        return new ByteArrayInputStream(sql.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Keeps the lines of {@code source} that belong to {@code dialect}, with its includes expanded.
     *
     * @throws IllegalArgumentException if the dialect is unknown or a directive is malformed
     */
    static String render(String source, String dialect, ResourceReader includes) throws IOException {
        if (!DIALECTS.contains(dialect)) {
            throw new IllegalArgumentException("Unknown database: '" + dialect + "'");
        }
        StringBuilder out = new StringBuilder(source.length());
        boolean inBlock = false;
        boolean active = true;
        List<String> lines = source.lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.strip();
            if (!trimmed.startsWith(DIRECTIVE)) {
                if (active) {
                    out.append(line).append('\n');
                }
            } else if (trimmed.startsWith(IF)) {
                if (inBlock) {
                    throw malformed(i, "--#if blocks do not nest");
                }
                inBlock = true;
                active = selects(trimmed.substring(IF.length()), dialect, i);
            } else if (trimmed.equals(ENDIF)) {
                if (!inBlock) {
                    throw malformed(i, "--#endif without --#if");
                }
                inBlock = false;
                active = true;
            } else if (trimmed.startsWith(INCLUDE)) {
                String path = trimmed.substring(INCLUDE.length()).strip();
                if (!INCLUDE_PATH.matcher(path).matches()) {
                    throw malformed(i, "includes name a conversion script as conversion/{db}/{db}_<name>.sql");
                }
                if (active) {
                    String script = includes.read("/" + path.replace(DB, dialect));
                    script.lines().forEach(included -> out.append(included).append('\n'));
                }
            } else {
                throw malformed(i, "unknown directive '" + trimmed + "'");
            }
        }
        if (inBlock) {
            throw malformed(lines.size() - 1, "--#if without --#endif");
        }
        return out.toString();
    }

    private static boolean selects(String names, String dialect, int line) {
        boolean selected = false;
        for (String name : WORDS.split(names.strip())) {
            if (!DIALECTS.contains(name)) {
                throw malformed(line, "unknown database '" + name + "'");
            }
            selected |= name.equals(dialect);
        }
        return selected;
    }

    private static IllegalArgumentException malformed(int index, String problem) {
        return new IllegalArgumentException("Line " + (index + 1) + ": " + problem);
    }

    static String readResource(String resource) throws IOException {
        try (InputStream in = resourceStream(resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** ResourceUtils reports a missing resource as an IllegalArgumentException (or, when mocked, null). */
    private static InputStream resourceStream(String resource) throws IOException {
        String missing = "SQL resource not found at: '" + resource + "'";
        InputStream in;
        try {
            in = ResourceUtils.getResource(resource);
        } catch (IllegalArgumentException e) {
            throw new IOException(missing, e);
        }
        if (in == null) {
            throw new IOException(missing);
        }
        return in;
    }
}
