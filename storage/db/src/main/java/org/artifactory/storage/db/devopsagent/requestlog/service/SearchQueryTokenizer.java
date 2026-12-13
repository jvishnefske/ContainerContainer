package org.artifactory.storage.db.devopsagent.requestlog.service;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Server-side tokenizer for the {@code search} query parameter. Produces a
 * {@code to_tsquery('simple', ?)}-safe string by stripping the special tsquery characters and
 * joining surviving tokens with the documented operator. Pure function — no I/O, no state.
 * <p>
 * Algorithm (mirrors the API documentation §8.1):
 * <ol>
 *   <li>Split on whitespace ({@link Character#isWhitespace}, so Unicode spaces such as U+2003 too) and the characters
 *   {@code , | : ; /}.</li>
 *   <li>Strip the special tsquery characters {@code & | ! ( ) < ' \} and NUL from each token.</li>
 *   <li>Drop empty tokens.</li>
 *   <li>Join the survivors with {@code |} (OR mode) or {@code &} (AND mode).</li>
 * </ol>
 * Every character tsquery input gives a meaning to is removed or splits: an operand such as {@code a<b} (an
 * incomplete {@code <->} operator), {@code 'a} (an open quote), {@code a\} (a dangling escape) or two words joined by
 * a Unicode space is a syntax error in {@code to_tsquery}, which would fail the whole request. NUL (U+0000) cannot
 * be sent to PostgreSQL in a text parameter at all ("invalid byte sequence for encoding UTF8: 0x00").
 * Returns an empty string when no tokens survive — callers should not pass an empty result to
 * {@code to_tsquery} (it would raise).
 */
public final class SearchQueryTokenizer {

    /** Java whitespace, not just ASCII {@code \s}: PostgreSQL also separates words on Unicode spaces. */
    private static final Pattern SEPARATORS = Pattern.compile("[\\p{javaWhitespace},|:;/]+");
    /** Operators ({@code & | ! ( )}, {@code <} of {@code <->}), the quote and escape of tsquery, and NUL. */
    private static final Pattern SPECIAL = Pattern.compile("[&|!()<'\\\\\\x00]");

    private SearchQueryTokenizer() {
        // utility
    }

    public static String tokenize(String raw, boolean matchAll) {
        if (StringUtils.isBlank(raw)) {
            return "";
        }
        // Split: whitespace OR any of , | : ; /  (/ handles URL path components)
        String[] split = SEPARATORS.split(raw);
        List<String> kept = new ArrayList<>(split.length);
        for (String token : split) {
            String stripped = SPECIAL.matcher(token).replaceAll("");
            if (!stripped.isEmpty()) {
                kept.add(stripped);
            }
        }
        if (kept.isEmpty()) {
            return "";
        }
        String op = matchAll ? "&" : "|";
        return String.join(op, kept);
    }
}
