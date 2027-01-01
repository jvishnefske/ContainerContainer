package org.artifactory.dapr;

import org.artifactory.dapr.app.DaprAppChannel;
import org.artifactory.dapr.jobs.QuartzCron;
import org.artifactory.dapr.queue.DedupingQueueConsumer;
import org.artifactory.dapr.workflow.CheckpointedWorkflows;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Status;
import org.artifactory.dapr.workflow.CheckpointedWorkflows.Step;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S12.1, S12.2 and S5.1 (design.md) against a real Dapr scheduler and daprd 1.19.3 (components/local): jobs fire
 * on the application channel, Quartz crons translate to schedules the scheduler accepts, a job trigger runs a
 * checkpointed workflow to completion in the sqlite state store, and a bulk subscription feeds the deduping queue
 * consumer.
 */
class DaprJobsIT {

    private static final String STORE = "statestore";
    private static final String QUEUE_TOPIC = "artifactory.queue.it";
    private static final LinkedBlockingQueue<String> TRIGGERS = new LinkedBlockingQueue<>();
    private static final AtomicInteger FAILING_TRIGGERS = new AtomicInteger();
    private static final List<List<String>> PROCESSED = new CopyOnWriteArrayList<>();
    private static final CountDownLatch QUEUE_DRAINED = new CountDownLatch(2);

    private static DaprAppChannel channel;
    private static DaprScheduler scheduler;
    private static Daprd daprd;
    private static HttpDaprClient client;
    private static CheckpointedWorkflows workflows;
    private static final List<String> STEPS = new CopyOnWriteArrayList<>();
    private static DedupingQueueConsumer<String> consumer;

    @BeforeAll
    static void start() throws Exception {
        channel = DaprAppChannel.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                Executors.newCachedThreadPool());
        channel.onJob("tick", (name, data) -> TRIGGERS.add(name + "=" + data));
        channel.onJob("failing", (name, data) -> {
            FAILING_TRIGGERS.incrementAndGet();
            throw new IllegalStateException("not yet");
        });
        channel.onJob("gc", (name, data) -> workflows.start("gc"));
        // the subscription must be registered before daprd starts: it reads /dapr/subscribe once
        channel.bulkSubscribe("pubsub", QUEUE_TOPIC, "/queue/it", 10, 200, entries -> {
            Map<String, DaprAppChannel.DeliveryStatus> statuses = queueConsumer().onBatch(entries);
            entries.forEach(e -> QUEUE_DRAINED.countDown());
            return statuses;
        });
        scheduler = DaprScheduler.start();
        daprd = Daprd.start(channel.port(), scheduler.address());
        client = new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(10));
        workflows = new CheckpointedWorkflows(client, STORE, Executors.newCachedThreadPool(),
                Executors.newSingleThreadScheduledExecutor(), Clock.systemUTC(), Duration.ofSeconds(30));
        workflows.register("gc", List.of(new Step("collect", runId -> STEPS.add("collect")),
                new Step("balance", runId -> STEPS.add("balance"))));
    }

    @AfterAll
    static void stop() throws Exception {
        if (workflows != null) {
            workflows.close();
        }
        if (daprd != null) {
            daprd.close();
        }
        if (scheduler != null) {
            scheduler.close();
        }
        if (channel != null) {
            channel.close();
        }
    }

    @Test
    void aRecurringJobFiresOnTheChannelUntilDeleted() throws Exception {
        String schedule = QuartzCron.toDapr("*/1 * * * * ?").orElseThrow();
        client.scheduleJob("tick", DaprJob.recurring(schedule, "{\"n\":1}"), false);

        assertThat(TRIGGERS.poll(15, TimeUnit.SECONDS)).isEqualTo("tick={\"n\":1}");
        assertThat(TRIGGERS.poll(15, TimeUnit.SECONDS)).isEqualTo("tick={\"n\":1}");
        assertThat(client.getJob("tick").orElseThrow().schedule()).isEqualTo(schedule);

        assertThatThrownBy(() -> client.scheduleJob("tick", DaprJob.recurring("@every 1h", null), false))
                .isInstanceOf(DaprJobExistsException.class);
        client.scheduleJob("tick", DaprJob.recurring("@every 1h", "{\"n\":2}"), true);
        assertThat(client.getJob("tick").orElseThrow().dataJson()).isEqualTo("{\"n\":2}");

        client.deleteJob("tick");
        assertThat(client.getJob("tick")).isEmpty();
        client.deleteJob("tick");
    }

    @Test
    void aFailingTriggerIsRetriedByTheScheduler() throws Exception {
        client.scheduleJob("failing", DaprJob.once("1s", null), false);

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (FAILING_TRIGGERS.get() < 2 && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(FAILING_TRIGGERS.get()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void translatedQuartzCronsAreAcceptedByTheScheduler() {
        List<String> quartz = List.of("0 0 /4 * * ?", "0 0 2 ? * *", "0 15 10 ? * MON-FRI", "0 0 4 ? * 1",
                "0 0 4 ? * 2-6/2", "0 0 12 1 JAN,JUL ?", "0 0/30 8-18 * * ?");
        List<String> rejected = new ArrayList<>();
        for (String expression : quartz) {
            String name = "cron-" + UUID.randomUUID();
            String schedule = QuartzCron.toDapr(expression).orElseThrow();
            try {
                client.scheduleJob(name, DaprJob.recurring(schedule, null), false);
                client.deleteJob(name);
            } catch (DaprException e) {
                rejected.add(expression + " -> " + schedule + ": " + e.getMessage());
            }
        }
        assertThat(rejected).isEmpty();
        assertThatThrownBy(() -> client.scheduleJob("bad", DaprJob.recurring("0 0 4 L * *", null), false))
                .isInstanceOf(DaprException.class).hasMessageContaining("validation");
    }

    @Test
    void aJobTriggerRunsTheWorkflowToCompletionInTheStateStore() throws Exception {
        client.scheduleJob("gc", DaprJob.once("1s", "{\"workflow\":\"gc\"}"), false);

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline && workflows.status("gc").map(r -> r.status() != Status.COMPLETED)
                .orElse(true)) {
            Thread.sleep(100);
        }
        assertThat(workflows.status("gc").orElseThrow().status()).isEqualTo(Status.COMPLETED);
        assertThat(STEPS).containsExactly("collect", "balance");
    }

    @Test
    void theSidecarIsUsableBeforeTheApplicationChannelListens() throws Exception {
        // Artifactory opens its channel late in startup; its Dapr seams must work before that
        // (no scheduler: a second sidecar of the same app id would share the job triggers of the other tests)
        try (Daprd early = Daprd.start(Daprd.freePort(), null)) {
            HttpDaprClient c = new HttpDaprClient(early.endpoint(), null, Duration.ofSeconds(10));
            assertThat(c.isHealthy()).isTrue();
            c.saveState(STORE, "early", "1");
            assertThat(c.getState(STORE, "early")).isPresent();
        }
    }

    @Test
    void compareAndSetAndTtlHoldOnSqlite() throws Exception {
        client.saveState(STORE, "cas", "{\"n\":1}");
        String etag = client.getState(STORE, "cas").orElseThrow().etag();
        client.saveState(STORE, "cas", "{\"n\":2}", etag, null);
        assertThatThrownBy(() -> client.saveState(STORE, "cas", "{\"n\":3}", etag, null))
                .isInstanceOf(DaprEtagMismatchException.class);
        assertThatThrownBy(() -> client.saveState(STORE, "cas-absent", "{}", etag, null))
                .isInstanceOf(DaprEtagMismatchException.class);

        client.saveState(STORE, "ttl", "1", null, Duration.ofSeconds(1));
        assertThat(client.getState(STORE, "ttl")).isPresent();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (client.getState(STORE, "ttl").isPresent() && System.nanoTime() < deadline) {
            Thread.sleep(200);
        }
        assertThat(client.getState(STORE, "ttl")).isEmpty();
    }

    @Test
    void aBulkSubscriptionFeedsTheQueueAndRedeliveredIdsAreSkipped() throws Exception {
        String id = UUID.randomUUID().toString();
        byte[] event = ("{\"specversion\":\"1.0\",\"id\":\"" + id + "\",\"source\":\"it\",\"type\":\"it\","
                + "\"datacontenttype\":\"application/json\",\"data\":\"create:/libs/a\"}")
                .getBytes(StandardCharsets.UTF_8);
        // the same CloudEvent twice: what an at-least-once broker redelivers
        client.publish("pubsub", QUEUE_TOPIC, event, "application/cloudevents+json", Map.of());
        client.publish("pubsub", QUEUE_TOPIC, event, "application/cloudevents+json", Map.of());

        assertThat(QUEUE_DRAINED.await(20, TimeUnit.SECONDS)).isTrue();
        assertThat(PROCESSED).containsExactly(List.of("create:/libs/a"));
        assertThat(client.getState(STORE, "queue-it-done-" + id)).isPresent();
    }

    private static synchronized DedupingQueueConsumer<String> queueConsumer() {
        if (consumer == null) {
            consumer = new DedupingQueueConsumer<>(client, STORE, "it", data -> data.asText(),
                    UnaryOperator.identity(), PROCESSED::add, Duration.ofMinutes(10));
        }
        return consumer;
    }
}
