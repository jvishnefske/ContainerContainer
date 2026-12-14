package org.artifactory.storage.db.devopsagent.errorcatalog.model;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Builds the argument of {@code to_tsquery('english', ?)} for the error-catalog search from free-form text. Pure
 * functions, no I/O or state.
 * <ol>
 *   <li>Split on whitespace ({@link Character#isWhitespace}, so Unicode spaces such as U+2003 too).</li>
 *   <li>Strip the tsquery metacharacters {@code & | ! ( ) : * < > ' \} and NUL from each term.</li>
 *   <li>Drop empty terms.</li>
 *   <li>Join the survivors with {@code " & "} (match all) or {@code " | "} (match any).</li>
 * </ol>
 * Each removed character has a meaning in tsquery input, and in an operand it is a syntax error that fails the whole
 * request: {@code it's} (an open quote), {@code a\} (a dangling escape), {@code a<b} (an incomplete {@code <->}),
 * two words joined by a Unicode space (two operands without an operator). NUL cannot be sent to PostgreSQL in a text
 * parameter at all. The same rules as the request log's {@code SearchQueryTokenizer}, except that this search keeps
 * its documented behaviour: it also strips {@code : * >} rather than splitting on {@code :}, and does not split on
 * {@code , ; /}.
 */
public final class ErrorCatalogTsquery {

    /** Operators, weight and prefix markers, the quote and escape of tsquery input, and NUL. */
    private static final String METACHARACTERS = "&|!():*<>'\\\u0000";
    /** Java whitespace, not only ASCII {@code \s}: PostgreSQL also separates words on Unicode spaces. */
    private static final Pattern SEPARATORS = Pattern.compile("\\p{javaWhitespace}+");

    private ErrorCatalogTsquery() {
        // utility
    }

    /**
     * The search terms of {@code search}, each non-empty and free of whitespace and tsquery metacharacters; empty
     * when {@code search} is null or no term survives.
     */
    public static List<String> terms(String search) {
        if (search == null) {
            return List.of();
        }
        List<String> terms = new ArrayList<>();
        for (String raw : SEPARATORS.split(search)) {
            String term = strip(raw);
            if (!term.isEmpty()) {
                terms.add(term);
            }
        }
        return terms;
    }

    /** The {@code to_tsquery} argument for {@code terms}, or null when there are none (an empty query would raise). */
    public static String join(List<String> terms, boolean matchAll) {
        if (terms.isEmpty()) {
            return null;
        }
        return String.join(matchAll ? " & " : " | ", terms);
    }

    /** The characters stripped from each term. */
    public static char[] metacharacters() {
        return METACHARACTERS.toCharArray();
    }

    private static String strip(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (METACHARACTERS.indexOf(c) < 0) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
