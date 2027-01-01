package org.artifactory.dapr.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.StateEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Long-running maintenance work (garbage collection, cleanup) as workflows whose progress lives in a Dapr state store,
 * so a run survives a restart and a cluster runs it once.
 * <p>
 * Why not Dapr Workflow: a Dapr workflow is code hosted by a Dapr SDK's workflow worker (durabletask over gRPC); the
 * sidecar's HTTP API only starts, queries and stops workflows that such a worker defines. The fork keeps the Dapr SDK
 * out of the WAR (docs/dapr-migration.md), so it keeps the same contract with the building blocks it already uses:
 * <ul>
 *     <li>one state record per workflow ({@code workflow-<name>}): run id, status, the next step to run, owner and
 *     lease expiry;</li>
 *     <li>a run is claimed with an etag compare-and-set, so only one process runs a workflow at a time; the owner
 *     renews its lease while a step runs;</li>
 *     <li>after each step the record moves to the next step (the checkpoint). A process that dies mid-step leaves a
 *     RUNNING record whose lease runs out; the next {@link #start} or {@link #resumeStale} takes it over and runs the
 *     interrupted step again, so steps must be idempotent (GC and cleanup are: they re-scan what is left);</li>
 *     <li>a step that throws ends the run as FAILED; the next trigger starts a new run from the first step.</li>
 * </ul>
 * Triggers come from Dapr jobs ({@link org.artifactory.dapr.app.DaprAppChannel#onJob}); the scheduler fires a job
 * once per application id, and the claim makes a duplicate trigger harmless.
 */
public final class CheckpointedWorkflows implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(CheckpointedWorkflows.class);
    private static final String KEY_PREFIX = "workflow-";

    /** Status of a run. */
    public enum Status { RUNNING, COMPLETED, FAILED }

    /** What {@link #start} did. */
    public enum Outcome { STARTED, RESUMED, ALREADY_RUNNING, UNKNOWN_WORKFLOW }

    /** One named, idempotent unit of work. */
    public record Step(String name, Action action) {
        public Step {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(action, "action");
        }
    }

    /** The body of a step. */
    @FunctionalInterface
    public interface Action {
        void run(String runId) throws Exception;
    }

    /** The persisted state of a workflow's latest run. */
    public record Run(String workflow, String runId, Status status, int nextStep, String owner, long leaseUntilMillis,
                      long startedMillis, long finishedMillis, String error) {
    }

    /** The result of {@link #start}: {@code completion} finishes with the run's final state, null unless started. */
    public record Start(Outcome outcome, String runId, CompletableFuture<Run> completion) {
    }

    private final DaprClient client;
    private final String store;
    private final ExecutorService executor;
    private final ScheduledExecutorService leases;
    private final Clock clock;
    private final Duration lease;
    private final String owner = UUID.randomUUID().toString();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, List<Step>> workflows = new ConcurrentHashMap<>();

    /**
     * @param executor runs the steps
     * @param leases   renews the lease of running steps
     * @param lease    how long a claim holds without renewal; renewed every third of it
     */
    public CheckpointedWorkflows(DaprClient client, String store, ExecutorService executor,
            ScheduledExecutorService leases, Clock clock, Duration lease) {
        this.client = Objects.requireNonNull(client, "client");
        this.store = Objects.requireNonNull(store, "store");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.leases = Objects.requireNonNull(leases, "leases");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (lease.toMillis() < 3) {
            throw new IllegalArgumentException("lease too short: " + lease);
        }
        this.lease = lease;
    }

    /** Registers workflow {@code name}; registering a name again replaces its steps. */
    public void register(String name, List<Step> steps) {
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("A workflow needs at least one step: " + name);
        }
        workflows.put(name, List.copyOf(steps));
    }

    /** This process's owner id in run records. */
    public String owner() {
        return owner;
    }

    /** The latest run of {@code name}, if any. */
    public Optional<Run> status(String name) {
        return client.getState(store, KEY_PREFIX + name).map(entry -> read(name, entry.valueJson()));
    }

    /**
     * Starts a run of {@code name}, or resumes its interrupted run (RUNNING with an expired lease), unless a run holds
     * a live lease.
     */
    public Start start(String name) {
        return claim(name, true);
    }

    /** Resumes every registered workflow whose run was interrupted (for example by the restart of its owner). */
    public void resumeStale() {
        for (String name : workflows.keySet()) {
            Start start = claim(name, false);
            if (start.outcome() == Outcome.RESUMED) {
                log.info("Resumed interrupted workflow '{}' run {}", name, start.runId());
            }
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
        leases.shutdownNow();
    }

    private Start claim(String name, boolean startNew) {
        List<Step> steps = workflows.get(name);
        if (steps == null) {
            log.warn("No workflow '{}' registered", name);
            return new Start(Outcome.UNKNOWN_WORKFLOW, null, null);
        }
        String key = KEY_PREFIX + name;
        Optional<StateEntry> current = client.getState(store, key);
        long now = clock.millis();
        Run run;
        Outcome outcome;
        if (current.isPresent() && read(name, current.get().valueJson()).status() == Status.RUNNING) {
            Run previous = read(name, current.get().valueJson());
            if (previous.leaseUntilMillis() > now) {
                return new Start(Outcome.ALREADY_RUNNING, previous.runId(), null);
            }
            run = new Run(name, previous.runId(), Status.RUNNING, previous.nextStep(), owner, now + lease.toMillis(),
                    previous.startedMillis(), 0, null);
            outcome = Outcome.RESUMED;
        } else if (startNew) {
            run = new Run(name, UUID.randomUUID().toString(), Status.RUNNING, 0, owner, now + lease.toMillis(), now,
                    0, null);
            outcome = Outcome.STARTED;
        } else {
            return new Start(Outcome.ALREADY_RUNNING, current.map(e -> read(name, e.valueJson()).runId())
                    .orElse(null), null);
        }
        try {
            if (current.isPresent()) {
                client.saveState(store, key, write(run), current.get().etag(), null);
            } else {
                client.insertState(store, key, write(run));
            }
        } catch (DaprEtagMismatchException e) {
            // another process claimed it between our read and write
            return new Start(Outcome.ALREADY_RUNNING, null, null);
        }
        CompletableFuture<Run> completion = new CompletableFuture<>();
        Runner runner = new Runner(key, run, steps, completion);
        executor.execute(runner::runSteps);
        return new Start(outcome, run.runId(), completion);
    }

    /** Runs one claimed run's remaining steps, renewing the lease and checkpointing after each. */
    private final class Runner {
        private final String key;
        private final List<Step> steps;
        private final CompletableFuture<Run> completion;
        private Run run;
        private boolean lost;

        Runner(String key, Run run, List<Step> steps, CompletableFuture<Run> completion) {
            this.key = key;
            this.run = run;
            this.steps = steps;
            this.completion = completion;
        }

        void runSteps() {
            try {
                for (int i = run.nextStep(); i < steps.size(); i++) {
                    Step step = steps.get(i);
                    ScheduledFuture<?> renewal = leases.scheduleAtFixedRate(this::renew, lease.toMillis() / 3,
                            lease.toMillis() / 3, TimeUnit.MILLISECONDS);
                    Exception failure = null;
                    try {
                        log.info("Workflow '{}' run {}: step {} ({}/{})", run.workflow(), run.runId(), step.name(),
                                i + 1, steps.size());
                        step.action().run(run.runId());
                    } catch (Exception e) {
                        failure = e;
                    } finally {
                        renewal.cancel(false);
                    }
                    boolean last = i + 1 == steps.size();
                    Run next = failure != null
                            ? copy(i, Status.FAILED, clock.millis(), step.name() + ": " + failure.getMessage())
                            : copy(i + 1, last ? Status.COMPLETED : Status.RUNNING, last ? clock.millis() : 0, null);
                    if (!checkpoint(next)) {
                        log.warn("Workflow '{}' run {} lost its claim after step {}; stopping", run.workflow(),
                                run.runId(), step.name());
                        completion.complete(run);
                        return;
                    }
                    if (failure != null) {
                        log.error("Workflow '{}' run {} failed in step {}", run.workflow(), run.runId(), step.name(),
                                failure);
                        break;
                    }
                }
                completion.complete(run);
            } catch (RuntimeException e) {
                log.error("Workflow '{}' run {} stopped: {}", run.workflow(), run.runId(), e.getMessage(), e);
                completion.completeExceptionally(e);
            }
        }

        private Run copy(int nextStep, Status status, long finished, String error) {
            return new Run(run.workflow(), run.runId(), status, nextStep, owner,
                    status == Status.RUNNING ? clock.millis() + lease.toMillis() : 0, run.startedMillis(), finished,
                    error);
        }

        private synchronized void renew() {
            if (!lost && !checkpoint(copy(run.nextStep(), Status.RUNNING, 0, null))) {
                log.warn("Workflow '{}' run {} lost its lease", run.workflow(), run.runId());
            }
        }

        /** Writes {@code next} if this process still owns the run; false once another process took it over. */
        private synchronized boolean checkpoint(Run next) {
            if (lost) {
                return false;
            }
            try {
                Optional<StateEntry> current = client.getState(store, key);
                if (current.isEmpty() || !owns(read(run.workflow(), current.get().valueJson()))) {
                    lost = true;
                    return false;
                }
                client.saveState(store, key, write(next), current.get().etag(), null);
                run = next;
                return true;
            } catch (DaprEtagMismatchException e) {
                lost = true;
                return false;
            }
        }

        private boolean owns(Run stored) {
            return owner.equals(stored.owner()) && run.runId().equals(stored.runId());
        }
    }

    private String write(Run run) {
        ObjectNode node = mapper.createObjectNode()
                .put("runId", run.runId())
                .put("status", run.status().name())
                .put("nextStep", run.nextStep())
                .put("owner", run.owner())
                .put("leaseUntil", run.leaseUntilMillis())
                .put("started", run.startedMillis())
                .put("finished", run.finishedMillis());
        if (run.error() != null) {
            node.put("error", run.error());
        }
        return node.toString();
    }

    private Run read(String workflow, String json) {
        try {
            JsonNode node = mapper.readTree(json);
            return new Run(workflow, node.path("runId").asText(), Status.valueOf(node.path("status").asText()),
                    node.path("nextStep").asInt(), node.path("owner").asText(), node.path("leaseUntil").asLong(),
                    node.path("started").asLong(), node.path("finished").asLong(),
                    node.hasNonNull("error") ? node.get("error").asText() : null);
        } catch (IOException e) {
            throw new UncheckedIOException("Workflow record of '" + workflow + "' is not JSON", e);
        }
    }
}
