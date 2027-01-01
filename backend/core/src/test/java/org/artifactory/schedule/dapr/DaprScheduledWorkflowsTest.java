package org.artifactory.schedule.dapr;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.DaprJob;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.app.DaprAppChannel;
import org.artifactory.dapr.workflow.CheckpointedWorkflows;
import org.artifactory.schedule.QuartzCommand;
import org.artifactory.sh.cleanup.job.BinaryStoreGarbageCollectorJob;
import org.artifactory.sh.cleanup.job.BinaryStoreTrashCleanupGCJob;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S12.3: GC and trash cleanup on Dapr: the schedule becomes a Dapr job, a trigger on the application channel runs
 * the Quartz command through a workflow, and whatever Dapr cannot take stays on Quartz with no Dapr job left behind.
 */
class DaprScheduledWorkflowsTest {

    private final InMemoryDaprClient dapr = new InMemoryDaprClient();
    private final List<Class<? extends QuartzCommand>> ran = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newHttpClient();
    private DaprAppChannel channel;
    private DaprScheduledWorkflows scheduling;

    @BeforeEach
    void start() throws Exception {
        channel = DaprAppChannel.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), null);
        scheduling = scheduling(dapr);
    }

    @AfterEach
    void stop() {
        scheduling.close();
    }

    @Test
    void aGcCronBecomesADaprJobWhoseTriggerRunsTheGcCommand() throws Exception {
        assertThat(scheduling.scheduleCron("binaries-gc", "0 0 /4 * * ?", BinaryStoreGarbageCollectorJob.class))
                .isTrue();

        DaprJob job = dapr.getJob("artifactory-binaries-gc").orElseThrow();
        assertThat(job.schedule()).isEqualTo("0 0 0/4 * * *");
        assertThat(job.dataJson()).isEqualTo("{\"workflow\":\"binaries-gc\"}");

        assertThat(trigger("artifactory-binaries-gc")).isEqualTo(200);
        awaitRuns(1);
        assertThat(ran).containsExactly(BinaryStoreGarbageCollectorJob.class);
        assertThat(dapr.getState("statestore", "workflow-binaries-gc").orElseThrow().valueJson())
                .contains("\"status\":\"COMPLETED\"");
    }

    @Test
    void reschedulingReplacesTheJob() {
        scheduling.scheduleCron("binaries-gc", "0 0 /4 * * ?", BinaryStoreGarbageCollectorJob.class);
        scheduling.scheduleCron("binaries-gc", "0 30 2 ? * *", BinaryStoreGarbageCollectorJob.class);

        assertThat(dapr.getJob("artifactory-binaries-gc").orElseThrow().schedule()).isEqualTo("0 30 2 * * *");
    }

    @Test
    void aQuartzOnlyCronStaysOnQuartzAndRemovesTheOldJob() {
        scheduling.scheduleCron("binaries-gc", "0 0 /4 * * ?", BinaryStoreGarbageCollectorJob.class);

        assertThat(scheduling.scheduleCron("binaries-gc", "0 0 4 L * ?", BinaryStoreGarbageCollectorJob.class))
                .isFalse();
        assertThat(dapr.jobs()).isEmpty();
    }

    @Test
    void theTrashCleanupIntervalBecomesAnEveryJobWithItsInitialDelay() throws Exception {
        assertThat(scheduling.scheduleInterval("trash-binaries-cleanup-gc", TimeUnit.MINUTES.toMillis(10),
                TimeUnit.SECONDS.toMillis(90), BinaryStoreTrashCleanupGCJob.class)).isTrue();

        DaprJob job = dapr.getJob("artifactory-trash-binaries-cleanup-gc").orElseThrow();
        assertThat(job.schedule()).isEqualTo("@every 600s");
        assertThat(job.dueTime()).isEqualTo("90s");

        assertThat(trigger("artifactory-trash-binaries-cleanup-gc")).isEqualTo(200);
        awaitRuns(1);
        assertThat(ran).containsExactly(BinaryStoreTrashCleanupGCJob.class);
    }

    @Test
    void aZeroDelayStillWaitsOneSecondAndSubSecondIntervalsStayOnQuartz() {
        scheduling.scheduleInterval("t", 5000, 0, BinaryStoreTrashCleanupGCJob.class);
        assertThat(dapr.getJob("artifactory-t").orElseThrow().dueTime()).isEqualTo("1s");

        assertThat(scheduling.scheduleInterval("t", 999, 0, BinaryStoreTrashCleanupGCJob.class)).isFalse();
        assertThat(dapr.jobs()).isEmpty();
    }

    @Test
    void anUnreachableSidecarKeepsTheTaskOnQuartz() {
        DaprClient down = (DaprClient) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DaprClient.class}, (proxy, method, args) -> {
                    throw new DaprException("sidecar unreachable", null);
                });
        DaprScheduledWorkflows offline = scheduling(down);

        assertThat(offline.scheduleCron("binaries-gc", "0 0 /4 * * ?", BinaryStoreGarbageCollectorJob.class))
                .isFalse();
        assertThat(offline.scheduleCron("binaries-gc", "0 0 4 L * ?", BinaryStoreGarbageCollectorJob.class))
                .isFalse();
    }

    @Test
    void aFailingCommandFailsTheRunAndTheTriggerIsStillAcknowledged() throws Exception {
        DaprScheduledWorkflows failing = new DaprScheduledWorkflows(dapr, channel, workflows(dapr), command -> {
            throw new IllegalStateException("another GC is running");
        });
        failing.scheduleCron("binaries-gc", "0 0 /4 * * ?", BinaryStoreGarbageCollectorJob.class);

        assertThat(trigger("artifactory-binaries-gc")).isEqualTo(200);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && !dapr.getState("statestore", "workflow-binaries-gc")
                .map(e -> e.valueJson().contains("FAILED")).orElse(false)) {
            Thread.sleep(10);
        }
        assertThat(dapr.getState("statestore", "workflow-binaries-gc").orElseThrow().valueJson())
                .contains("another GC is running");
    }

    @Test
    void jobNamesArePrefixed() {
        assertThat(DaprScheduledWorkflows.jobName("binaries-gc")).isEqualTo("artifactory-binaries-gc");
        scheduling.scheduleInterval("we\"ird\\", 5000, 0, BinaryStoreTrashCleanupGCJob.class);
        assertThat(dapr.getJob("artifactory-we\"ird\\").orElseThrow().dataJson())
                .isEqualTo("{\"workflow\":\"we\\\"ird\\\\\"}");
    }

    private DaprScheduledWorkflows scheduling(DaprClient client) {
        return new DaprScheduledWorkflows(client, channel, workflows(client), ran::add);
    }

    private static CheckpointedWorkflows workflows(DaprClient client) {
        return new CheckpointedWorkflows(client, "statestore", Executors.newCachedThreadPool(),
                Executors.newSingleThreadScheduledExecutor(), Clock.systemUTC(), Duration.ofSeconds(30));
    }

    private int trigger(String job) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + channel.port() + "/job/" + job))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    private void awaitRuns(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (ran.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        // the checkpoint lands right after the command returns
        Thread.sleep(100);
    }
}
