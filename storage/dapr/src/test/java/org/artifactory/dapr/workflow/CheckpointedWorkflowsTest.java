package org.artifactory.dapr.workflow;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.ForwardingDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.ManualClock;
import org.artifactory.dapr.StateEntry;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Outcome;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Run;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Start;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Status;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Step;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S12.2: workflows checkpoint in the state store, run once at a time, resume after a crash and fail cleanly. */
class CheckpointedWorkflowsTest {

    private static final String STORE = "statestore";
    private static final Duration LEASE = Duration.ofSeconds(60);

    private final InMemoryDaprClient dapr = new InMemoryDaprClient();
    private final ManualClock clock = new ManualClock();
    private final List<String> ran = new CopyOnWriteArrayList<>();
    private CheckpointedWorkflows workflows;

    @AfterEach
    void close() {
        if (workflows != null) {
            workflows.close();
        }
    }

    @Test
    void runsEveryStepInOrderAndRecordsCompletion() throws Exception {
        workflows = workflows(dapr, LEASE);
        workflows.register("gc", List.of(step("collect"), step("balance")));

        Start start = workflows.start("gc");
        Run done = start.completion().get(10, TimeUnit.SECONDS);

        assertThat(start.outcome()).isEqualTo(Outcome.STARTED);
        assertThat(ran).containsExactly("collect:" + start.runId(), "balance:" + start.runId());
        assertThat(done.status()).isEqualTo(Status.COMPLETED);
        assertThat(done.nextStep()).isEqualTo(2);
        Run stored = workflows.status("gc").orElseThrow();
        assertThat(stored).isEqualTo(done);
        assertThat(stored.owner()).isEqualTo(workflows.owner());
        assertThat(stored.finishedMillis()).isEqualTo(clock.millis());
        assertThat(stored.leaseUntilMillis()).isZero();
        assertThat(stored.error()).isNull();

        Start again = workflows.start("gc");
        again.completion().get(10, TimeUnit.SECONDS);
        assertThat(again.outcome()).isEqualTo(Outcome.STARTED);
        assertThat(again.runId()).isNotEqualTo(start.runId());
    }

    @Test
    void aSecondTriggerWhileRunningDoesNotStartAnotherRun() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        workflows = workflows(dapr, LEASE);
        workflows.register("gc", List.of(new Step("collect", runId -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
        })));

        Start first = workflows.start("gc");
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        Start second = workflows.start("gc");
        CheckpointedWorkflows other = workflows(dapr, LEASE);
        other.register("gc", List.of(step("collect")));
        Start fromOtherNode = other.start("gc");
        other.close();
        release.countDown();

        assertThat(second.outcome()).isEqualTo(Outcome.ALREADY_RUNNING);
        assertThat(second.runId()).isEqualTo(first.runId());
        assertThat(second.completion()).isNull();
        assertThat(fromOtherNode.outcome()).isEqualTo(Outcome.ALREADY_RUNNING);
        assertThat(first.completion().get(10, TimeUnit.SECONDS).status()).isEqualTo(Status.COMPLETED);
        assertThat(ran).isEmpty();
    }

    @Test
    void aFailingStepEndsTheRunAndTheNextTriggerStartsOver() throws Exception {
        workflows = workflows(dapr, LEASE);
        workflows.register("cleanup", List.of(step("scan"), new Step("delete", runId -> {
            throw new IllegalStateException("binary store offline");
        }), step("never")));

        Run failed = workflows.start("cleanup").completion().get(10, TimeUnit.SECONDS);

        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(failed.nextStep()).isEqualTo(1);
        assertThat(failed.error()).isEqualTo("delete: binary store offline");
        assertThat(workflows.status("cleanup").orElseThrow().error()).isEqualTo("delete: binary store offline");
        assertThat(ran).hasSize(1);

        Start retry = workflows.start("cleanup");
        retry.completion().get(10, TimeUnit.SECONDS);
        assertThat(retry.outcome()).isEqualTo(Outcome.STARTED);
        assertThat(ran).hasSize(2).allMatch(s -> s.startsWith("scan:"));
    }

    @Test
    void anInterruptedRunResumesAtItsCheckpointOnceTheLeaseRunsOut() throws Exception {
        // a previous process finished step 0 and died in step 1
        dapr.saveState(STORE, "workflow-gc", "{\"runId\":\"r1\",\"status\":\"RUNNING\",\"nextStep\":1,"
                + "\"owner\":\"dead\",\"leaseUntil\":" + (clock.millis() + 1000) + ",\"started\":5,\"finished\":0}");
        workflows = workflows(dapr, LEASE);
        workflows.register("gc", List.of(step("a"), step("b"), step("c")));

        assertThat(workflows.start("gc").outcome()).isEqualTo(Outcome.ALREADY_RUNNING);
        workflows.resumeStale();
        assertThat(ran).isEmpty();

        clock.advance(Duration.ofSeconds(2));
        Start resumed = workflows.start("gc");
        Run done = resumed.completion().get(10, TimeUnit.SECONDS);

        assertThat(resumed.outcome()).isEqualTo(Outcome.RESUMED);
        assertThat(resumed.runId()).isEqualTo("r1");
        assertThat(ran).containsExactly("b:r1", "c:r1");
        assertThat(done.startedMillis()).isEqualTo(5);
        assertThat(done.status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void resumeStaleTakesOverInterruptedRunsOnly() throws Exception {
        dapr.saveState(STORE, "workflow-gc", "{\"runId\":\"r1\",\"status\":\"RUNNING\",\"nextStep\":0,"
                + "\"owner\":\"dead\",\"leaseUntil\":0,\"started\":0,\"finished\":0}");
        dapr.saveState(STORE, "workflow-done", "{\"runId\":\"r2\",\"status\":\"COMPLETED\",\"nextStep\":1,"
                + "\"owner\":\"dead\",\"leaseUntil\":0,\"started\":0,\"finished\":1}");
        workflows = workflows(dapr, LEASE);
        workflows.register("gc", List.of(step("a")));
        workflows.register("done", List.of(step("x")));
        workflows.register("never-ran", List.of(step("y")));

        workflows.resumeStale();

        awaitStatus("gc", Status.COMPLETED);
        assertThat(ran).containsExactly("a:r1");
        assertThat(workflows.status("done").orElseThrow().runId()).isEqualTo("r2");
        assertThat(workflows.status("never-ran")).isEmpty();
    }

    @Test
    void aRunThatLosesItsClaimStopsAfterTheCurrentStep() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        workflows = workflows(dapr, LEASE);
        workflows.register("gc", List.of(new Step("a", runId -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
        }), step("b")));

        Start start = workflows.start("gc");
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        // another node took the run over (for example after a long pause of this one)
        dapr.saveState(STORE, "workflow-gc", "{\"runId\":\"" + start.runId() + "\",\"status\":\"RUNNING\","
                + "\"nextStep\":0,\"owner\":\"other\",\"leaseUntil\":" + (clock.millis() + 60_000)
                + ",\"started\":0,\"finished\":0}");
        release.countDown();
        Run last = start.completion().get(10, TimeUnit.SECONDS);

        assertThat(last.nextStep()).isZero();
        assertThat(ran).isEmpty();
        assertThat(workflows.status("gc").orElseThrow().owner()).isEqualTo("other");
    }

    @Test
    void aDeletedRecordAlsoCountsAsALostClaim() throws Exception {
        workflows = workflows(dapr, LEASE);
        workflows.register("gc", List.of(new Step("a", runId -> dapr.deleteState(STORE, "workflow-gc", null)),
                step("b")));

        workflows.start("gc").completion().get(10, TimeUnit.SECONDS);

        assertThat(ran).isEmpty();
        assertThat(workflows.status("gc")).isEmpty();
    }

    @Test
    void theOwnerRenewsItsLeaseWhileAStepRuns() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Duration lease = Duration.ofMillis(150);
        workflows = workflows(dapr, lease);
        workflows.register("gc", List.of(new Step("long", runId -> release.await(10, TimeUnit.SECONDS))));

        Start start = workflows.start("gc");
        long firstLease = awaitStatus("gc", Status.RUNNING).leaseUntilMillis();
        clock.advance(Duration.ofSeconds(10));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (workflows.status("gc").orElseThrow().leaseUntilMillis() == firstLease
                && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Run renewed = workflows.status("gc").orElseThrow();
        release.countDown();

        assertThat(renewed.leaseUntilMillis()).isEqualTo(clock.millis() + lease.toMillis());
        assertThat(renewed.status()).isEqualTo(Status.RUNNING);
        assertThat(start.completion().get(10, TimeUnit.SECONDS).status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void aRenewalThatFindsAnotherOwnerMarksTheRunLost() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        workflows = workflows(dapr, Duration.ofMillis(60));
        workflows.register("gc", List.of(new Step("long", runId -> {
            dapr.saveState(STORE, "workflow-gc", "{\"runId\":\"" + runId + "\",\"status\":\"RUNNING\","
                    + "\"nextStep\":0,\"owner\":\"other\",\"leaseUntil\":0,\"started\":0,\"finished\":0}");
            release.await(300, TimeUnit.MILLISECONDS);
        }), step("b")));

        Run last = workflows.start("gc").completion().get(10, TimeUnit.SECONDS);

        assertThat(ran).isEmpty();
        assertThat(last.nextStep()).isZero();
        assertThat(workflows.status("gc").orElseThrow().owner()).isEqualTo("other");
    }

    @Test
    void aClaimThatLosesTheRaceReportsAlreadyRunning() {
        DaprClient racing = new ForwardingDaprClient(dapr) {
            @Override
            public void insertState(String store, String key, String valueJson) {
                throw new DaprEtagMismatchException("exists", "ERR_STATE_SAVE");
            }
        };
        workflows = workflows(racing, LEASE);
        workflows.register("gc", List.of(step("a")));

        Start start = workflows.start("gc");

        assertThat(start.outcome()).isEqualTo(Outcome.ALREADY_RUNNING);
        assertThat(start.runId()).isNull();
        assertThat(ran).isEmpty();
    }

    @Test
    void aCheckpointThatLosesTheRaceStopsTheRun() throws Exception {
        DaprClient racing = new ForwardingDaprClient(dapr) {
            @Override
            public void saveState(String store, String key, String valueJson, String etag, java.time.Duration ttl) {
                throw new DaprEtagMismatchException("stale", "ERR_STATE_SAVE");
            }
        };
        workflows = workflows(racing, LEASE);
        workflows.register("gc", List.of(step("a"), step("b")));

        Run last = workflows.start("gc").completion().get(10, TimeUnit.SECONDS);

        assertThat(ran).hasSize(1);
        assertThat(last.nextStep()).isZero();
    }

    @Test
    void aSidecarFailureDuringACheckpointFailsTheCompletion() {
        DaprClient down = new ForwardingDaprClient(dapr) {
            private int reads;

            @Override
            public Optional<StateEntry> getState(String store, String key) {
                if (++reads > 1) {
                    throw new DaprException("sidecar unreachable", null);
                }
                return super.getState(store, key);
            }
        };
        workflows = workflows(down, LEASE);
        workflows.register("gc", List.of(step("a")));

        Start start = workflows.start("gc");

        assertThatThrownBy(() -> start.completion().get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(DaprException.class);
    }

    @Test
    void rejectsBadDefinitionsAndUnknownWorkflows() {
        workflows = workflows(dapr, LEASE);

        assertThat(workflows.start("nope").outcome()).isEqualTo(Outcome.UNKNOWN_WORKFLOW);
        assertThat(workflows.status("nope")).isEmpty();
        assertThatThrownBy(() -> workflows.register("empty", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> workflows(dapr, Duration.ofMillis(2)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Step(null, runId -> { }))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Step("x", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aCorruptRecordIsReported() {
        dapr.saveState(STORE, "workflow-gc", "\"not an object\"");
        workflows = workflows(dapr, LEASE);

        assertThatThrownBy(() -> workflows.status("gc")).isInstanceOf(IllegalArgumentException.class);
        InMemoryDaprClient broken = new InMemoryDaprClient();
        DaprClient garbage = new ForwardingDaprClient(broken) {
            @Override
            public Optional<StateEntry> getState(String store, String key) {
                return Optional.of(new StateEntry(key, "{oops", "1"));
            }
        };
        CheckpointedWorkflows other = workflows(garbage, LEASE);
        assertThatThrownBy(() -> other.status("gc")).isInstanceOf(UncheckedIOException.class);
        other.close();
    }

    private Run awaitStatus(String name, Status status) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Optional<Run> run = workflows.status(name);
            if (run.isPresent() && run.get().status() == status) {
                return run.get();
            }
            Thread.sleep(10);
        }
        throw new AssertionError(name + " never reached " + status + ": " + workflows.status(name));
    }

    private Step step(String name) {
        return new Step(name, runId -> ran.add(name + ":" + runId));
    }

    private CheckpointedWorkflows workflows(DaprClient client, Duration lease) {
        return new CheckpointedWorkflows(client, STORE, Executors.newCachedThreadPool(),
                Executors.newSingleThreadScheduledExecutor(), clock, lease);
    }
}
