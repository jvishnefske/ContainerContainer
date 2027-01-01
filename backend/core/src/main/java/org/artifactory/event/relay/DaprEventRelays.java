package org.artifactory.event.relay;

import jakarta.annotation.PreDestroy;
import org.artifactory.dapr.relay.OutboxRelay;
import org.artifactory.spring.ContextCreationListener;

import java.time.Duration;
import java.util.List;

/**
 * The running event table relays. They start once the context is ready (the tables and the services reading them
 * are initialised by then) and stop with the context.
 */
public class DaprEventRelays implements ContextCreationListener {

    private final List<OutboxRelay> relays;
    private final Duration interval;

    public DaprEventRelays(List<OutboxRelay> relays, Duration interval) {
        this.relays = List.copyOf(relays);
        this.interval = interval;
    }

    public List<OutboxRelay> getRelays() {
        return relays;
    }

    @Override
    public void onContextCreated() {
        relays.forEach(relay -> relay.start(interval));
    }

    @PreDestroy
    public void stop() {
        relays.forEach(OutboxRelay::close);
    }
}
