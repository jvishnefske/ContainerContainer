package org.artifactory.schedule.dapr;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.DaprJob;
import org.artifactory.dapr.app.DaprAppChannel;
import org.artifactory.dapr.jobs.QuartzCron;
import org.artifactory.dapr.workflow.CheckpointedWorkflows;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Step;
import org.artifactory.schedule.QuartzCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Scheduled maintenance on Dapr (S12 of docs/dapr-migration.md): a Dapr job holds the schedule (durable in the Dapr
 * scheduler, fired once per application id however many replicas run), and each trigger starts a
 * {@link CheckpointedWorkflows} run whose step runs the existing Quartz command through the task service, so the
 * command's conflict rules ({@code commandsToStop}, singleton checks) still apply.
 * <p>
 * Selected with {@code artifactory.scheduler.transport=dapr} ({@link DaprSchedulingConfiguration}); Quartz stays the
 * default. Every scheduling call answers whether Dapr took the task: on false (a Quartz-only cron feature such as
 * {@code L} or {@code #}, or an unreachable sidecar) the caller schedules it on Quartz as before, and a Dapr job left
 * from an earlier schedule is deleted so the task never runs twice.
 */
public class DaprScheduledWorkflows implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DaprScheduledWorkflows.class);
    static final String JOB_PREFIX = "artifactory-";

    /** Runs one Quartz command to completion (the production one goes through the task service). */
    @FunctionalInterface
    public interface TaskRunner {
        void runAndWait(Class<? extends QuartzCommand> command) throws Exception;
    }

    private final DaprClient client;
    private final DaprAppChannel channel;
    private final CheckpointedWorkflows workflows;
    private final TaskRunner runner;

    public DaprScheduledWorkflows(DaprClient client, DaprAppChannel channel, CheckpointedWorkflows workflows,
            TaskRunner runner) {
        this.client = Objects.requireNonNull(client, "client");
        this.channel = Objects.requireNonNull(channel, "channel");
        this.workflows = Objects.requireNonNull(workflows, "workflows");
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    /**
     * Schedules {@code command} as workflow {@code workflow} on the Quartz cron {@code quartzCron}.
     *
     * @return true when Dapr took the schedule; false when the caller must keep it on Quartz
     */
    public boolean scheduleCron(String workflow, String quartzCron, Class<? extends QuartzCommand> command) {
        Optional<String> schedule = QuartzCron.toDapr(quartzCron);
        if (schedule.isEmpty()) {
            log.warn("Cron '{}' of {} uses a Quartz-only feature; it stays on Quartz", quartzCron, workflow);
            release(workflow);
            return false;
        }
        return schedule(workflow, DaprJob.recurring(schedule.get(), data(workflow)), command);
    }

    /**
     * Schedules {@code command} as workflow {@code workflow} every {@code intervalMillis}, first after
     * {@code initialDelayMillis}.
     *
     * @return true when Dapr took the schedule; false when the caller must keep it on Quartz
     */
    public boolean scheduleInterval(String workflow, long intervalMillis, long initialDelayMillis,
            Class<? extends QuartzCommand> command) {
        if (intervalMillis < 1000) {
            log.warn("Interval {} ms of {} is below Dapr's one-second resolution; it stays on Quartz", intervalMillis,
                    workflow);
            release(workflow);
            return false;
        }
        long every = TimeUnit.MILLISECONDS.toSeconds(intervalMillis);
        long due = Math.max(1, TimeUnit.MILLISECONDS.toSeconds(initialDelayMillis));
        return schedule(workflow, DaprJob.recurring("@every " + every + "s", data(workflow)).withDueTime(due + "s"),
                command);
    }

    /** The Dapr job name of {@code workflow}. */
    public static String jobName(String workflow) {
        return JOB_PREFIX + workflow;
    }

    @Override
    public void close() {
        channel.close();
        workflows.close();
    }

    private boolean schedule(String workflow, DaprJob job, Class<? extends QuartzCommand> command) {
        workflows.register(workflow, List.of(new Step(command.getSimpleName(), runId -> runner.runAndWait(command))));
        channel.onJob(jobName(workflow), (name, data) -> onTrigger(workflow));
        try {
            client.scheduleJob(jobName(workflow), job, true);
        } catch (DaprException e) {
            log.error("Could not schedule {} on Dapr ({}); it stays on Quartz", workflow, e.getMessage());
            return false;
        }
        log.info("Scheduled {} ({}) on Dapr job {}: {}", workflow, command.getSimpleName(), jobName(workflow),
                job.schedule());
        // a run this process's predecessor left half done continues now, not at the next trigger
        workflows.resumeStale();
        return true;
    }

    private void onTrigger(String workflow) {
        CheckpointedWorkflows.Start start = workflows.start(workflow);
        log.debug("Dapr job {} fired: {} run {}", jobName(workflow), start.outcome(), start.runId());
    }

    private void release(String workflow) {
        try {
            client.deleteJob(jobName(workflow));
        } catch (DaprException e) {
            log.warn("Could not delete Dapr job {}: {}", jobName(workflow), e.getMessage());
        }
    }

    private static String data(String workflow) {
        return "{\"workflow\":\"" + workflow.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
    }
}
