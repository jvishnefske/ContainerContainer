package org.artifactory.dapr.jobs;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * Translates a Quartz cron expression (what Artifactory's descriptors hold, for example the GC's
 * {@code 0 0 /4 * * ?}) into the six-field cron Dapr's scheduler parses.
 * <p>
 * Measured against the 1.19.3 scheduler: it takes exactly six fields, seconds first, accepts {@code ?}, names
 * ({@code SUN}, {@code MON-FRI}) and steps ({@code *}{@code /2}), numbers days of the week 0-6 from Sunday (Quartz:
 * 1-7 from Sunday), and rejects {@code L}, {@code W}, {@code #} and a year field. Quartz reads a bare {@code /4} as
 * {@code 0/4}; Dapr needs the start written out. Expressions that use a Quartz-only feature translate to empty: the
 * caller keeps that job on Quartz.
 */
public final class QuartzCron {

    private static final Pattern NUMBER = Pattern.compile("\\d+");

    private QuartzCron() {
    }

    /** The Dapr schedule for {@code quartz}, or empty when Dapr's scheduler cannot express it. */
    public static Optional<String> toDapr(String quartz) {
        if (quartz == null) {
            return Optional.empty();
        }
        String[] fields = quartz.trim().toUpperCase(Locale.ROOT).split("\\s+");
        if (fields.length == 7 && ("*".equals(fields[6]) || "?".equals(fields[6]))) {
            fields = Arrays.copyOf(fields, 6);
        }
        if (fields.length != 6 || fields[0].isEmpty()) {
            return Optional.empty();
        }
        String dayOfMonth = fields[3];
        String dayOfWeek = fields[5];
        if (dayOfMonth.contains("L") || dayOfMonth.contains("W") || dayOfWeek.contains("L")
                || dayOfWeek.contains("#")) {
            return Optional.empty();
        }
        StringJoiner out = new StringJoiner(" ");
        for (int i = 0; i < 6; i++) {
            String field = "?".equals(fields[i]) ? "*" : fields[i];
            String translated = i == 5 ? dayOfWeek(field) : field;
            if (translated == null) {
                return Optional.empty();
            }
            out.add(startSteps(translated));
        }
        return Optional.of(out.toString());
    }

    /** Quartz's {@code /n} means {@code 0/n} (from the field's first value); Dapr needs it spelled out. */
    private static String startSteps(String field) {
        StringJoiner out = new StringJoiner(",");
        for (String part : field.split(",", -1)) {
            out.add(part.startsWith("/") ? "0" + part : part);
        }
        return out.toString();
    }

    /** Shifts numeric days of the week from Quartz's 1-7 to Dapr's 0-6; names pass unchanged. */
    private static String dayOfWeek(String field) {
        StringJoiner out = new StringJoiner(",");
        for (String part : field.split(",", -1)) {
            String range = part;
            String step = "";
            int slash = part.indexOf('/');
            if (slash >= 0) {
                range = part.substring(0, slash);
                step = part.substring(slash);
            }
            StringJoiner bounds = new StringJoiner("-");
            for (String bound : range.split("-", -1)) {
                if (NUMBER.matcher(bound).matches()) {
                    int day = Integer.parseInt(bound);
                    if (day < 1 || day > 7) {
                        return null;
                    }
                    bounds.add(Integer.toString(day - 1));
                } else {
                    bounds.add(bound);
                }
            }
            String shifted = bounds.toString();
            // Quartz's "/2" in this field starts from its first day (1, Sunday): Dapr's 0
            out.add((shifted.isEmpty() && !step.isEmpty() ? "0" : shifted) + step);
        }
        return out.toString();
    }
}
