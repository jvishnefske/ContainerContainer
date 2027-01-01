package org.artifactory.jfbus;

import lombok.extern.slf4j.Slf4j;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Drains the JFBus outbox table to Dapr pub/sub: every {@code interval} it asks the {@link OutboxOperator} to flush
 * each tenant's pending events (through {@link DaprJfbusEventsApi}), for at most {@code maxFlush} per run. A batch
 * whose publish fails stays in the table and is retried on a later run, so an event written with its transaction is
 * published at least once after the sidecar comes back.
 * <p>
 * This replaces the JFBus {@code OutboxJobScheduler}, which coordinates flushes through job topics on the JFBus broker;
 * the fork runs a single node, so one in-process timer is enough.
 */
@Slf4j
class DaprOutboxRelay {

    private final OutboxOperator operator;
    private final Duration interval;
    private final Duration maxFlush;
    private ScheduledExecutorService executor;

    DaprOutboxRelay(OutboxOperator operator, Duration interval, Duration maxFlush) {
        this.operator = operator;
        this.interval = interval;
        this.maxFlush = maxFlush;
    }

    synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "dapr-outbox-relay");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::flushOnce, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
        log.info("Relaying the JFBus outbox to Dapr pub/sub every {} ms", interval.toMillis());
    }

    synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    synchronized boolean isRunning() {
        return executor != null;
    }

    /**
     * Flushes every tenant's pending events once.
     *
     * @return the number of events published
     */
    int flushOnce() {
        int published = 0;
        try {
            for (String tenant : operator.getBridgeProvider().getAllTenants()) {
                published += operator.flushPendingEvents(tenant, Instant.now().plus(maxFlush));
            }
        } catch (RuntimeException e) {
            // keep the timer alive: the events stay in the outbox and the next run retries them
            log.warn("Relaying the JFBus outbox to Dapr failed; retrying in {} ms: {}", interval.toMillis(),
                    e.getMessage());
            log.debug("Outbox relay failure", e);
        }
        return published;
    }
}
