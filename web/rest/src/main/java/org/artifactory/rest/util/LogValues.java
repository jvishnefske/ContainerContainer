package org.artifactory.rest.util;

/**
 * Request values on their way into a log line: line breaks and tabs become '_', so a value can't end the line and
 * forge the entries that follow it.
 */
public final class LogValues {

    private LogValues() {
    }

    /** {@code value} on one line (null stays null). */
    public static String oneLine(String value) {
        if (value == null) {
            return null;
        }
        return value.replaceAll("[\n\r\t]", "_");
    }
}
