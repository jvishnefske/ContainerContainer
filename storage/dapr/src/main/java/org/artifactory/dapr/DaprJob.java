package org.artifactory.dapr;

import java.util.Objects;

/**
 * A job for the Dapr jobs API. At least one of {@code schedule} and {@code dueTime} is set.
 *
 * @param schedule the recurrence: a six-field cron expression with seconds first ({@code 0 0 4 * * *}), as Dapr's
 *                 scheduler parses it (no {@code L}, {@code W}, {@code #} or year field), or {@code @every 1h30m},
 *                 {@code @daily}, ...; null for a one-shot job
 * @param dueTime  when the first trigger fires: a duration ({@code 30s}) or an RFC 3339 time; null for "per
 *                 schedule"
 * @param repeats  how many times the job fires at most, or null for no limit
 * @param ttl      when the job expires (duration or RFC 3339 time), or null for never
 * @param dataJson the JSON document sent as the body of every trigger, or null for none
 */
public record DaprJob(String schedule, String dueTime, Integer repeats, String ttl, String dataJson) {

    public DaprJob {
        if (schedule == null && dueTime == null) {
            throw new IllegalArgumentException("A Dapr job needs a schedule or a due time");
        }
    }

    /** A recurring job. */
    public static DaprJob recurring(String schedule, String dataJson) {
        return new DaprJob(Objects.requireNonNull(schedule, "schedule"), null, null, null, dataJson);
    }

    /** A one-shot job, fired once after {@code dueTime}. */
    public static DaprJob once(String dueTime, String dataJson) {
        return new DaprJob(null, Objects.requireNonNull(dueTime, "dueTime"), null, null, dataJson);
    }

    /** This job with its first trigger at {@code dueTime}. */
    public DaprJob withDueTime(String dueTime) {
        return new DaprJob(schedule, dueTime, repeats, ttl, dataJson);
    }
}
