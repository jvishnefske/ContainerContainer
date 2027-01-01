package org.artifactory.event.relay;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.dapr.relay.OutboxRelay;
import org.artifactory.spring.ConditionalOnExpression;
import org.artifactory.storage.db.event.dao.StorageEventsDao;
import org.artifactory.storage.event.EventsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Wires the relay of the node and storage event tables to Dapr pub/sub (S4 in docs/dapr-migration.md) when
 * {@code artifactory.dapr.eventRelay.enabled=true}. Off by default: nothing changes for the tables or their
 * consumers either way; the relay only reads committed rows and publishes them.
 * <p>
 * Properties (prefix {@code artifactory.dapr.eventRelay.}):
 * <ul>
 *     <li>{@code enabled} (false);</li>
 *     <li>{@code nodeEvents.enabled}, {@code storageEvents.enabled} (true): which tables are relayed;</li>
 *     <li>{@code pubsub} ({@code pubsub}) and {@code statestore} ({@code statestore}, holds the cursors
 *     {@code outbox-relay-node_events} and {@code outbox-relay-storage_events}): component names;</li>
 *     <li>{@code endpoint} (from {@code DAPR_HTTP_ENDPOINT} or {@code DAPR_HTTP_PORT}) and {@code timeoutSeconds}
 *     (10): the sidecar;</li>
 *     <li>{@code source} ({@code artifactory}): the CloudEvents {@code source};</li>
 *     <li>{@code intervalMillis} (2000), {@code batchSize} (500): polling;</li>
 *     <li>{@code startFrom} ({@code latest} or {@code earliest}, default {@code latest}): where a relay without a
 *     saved cursor starts;</li>
 *     <li>{@code storageEvents.settleMillis} (5000): minimum age of a storage event before it is published.</li>
 * </ul>
 */
@Configuration
@ConditionalOnExpression(DaprEventRelayConfiguration.ENABLED_EXPRESSION)
public class DaprEventRelayConfiguration {

    static final String ENABLED_EXPRESSION = "${artifactory.dapr.eventRelay.enabled:false}";
    private static final String P = "${artifactory.dapr.eventRelay.";

    @Bean
    public DaprEventRelays daprEventRelays(EventsService eventsService, StorageEventsDao storageEventsDao,
            @Value(P + "nodeEvents.enabled:true}") boolean nodeEvents,
            @Value(P + "storageEvents.enabled:true}") boolean storageEvents,
            @Value(P + "pubsub:pubsub}") String pubsub,
            @Value(P + "statestore:statestore}") String statestore,
            @Value(P + "endpoint:}") String endpoint,
            @Value(P + "timeoutSeconds:10}") long timeoutSeconds,
            @Value(P + "source:artifactory}") String source,
            @Value(P + "intervalMillis:2000}") long intervalMillis,
            @Value(P + "batchSize:500}") int batchSize,
            @Value(P + "startFrom:latest}") String startFrom,
            @Value(P + "storageEvents.settleMillis:5000}") long storageSettleMillis) {
        DaprClient client = HttpDaprClient.fromEnvironment(System.getenv(), endpoint,
                Duration.ofSeconds(timeoutSeconds));
        DaprEventPublisher publisher = new DaprEventPublisher(client, pubsub, new ObjectMapper());
        OutboxRelay.StartFrom start = OutboxRelay.StartFrom.valueOf(startFrom.trim().toUpperCase(Locale.ROOT));
        List<OutboxRelay> relays = new ArrayList<>();
        if (nodeEvents) {
            relays.add(new OutboxRelay("node_events", new NodeEventsOutboxSource(eventsService, source), publisher,
                    client, statestore, batchSize, Duration.ZERO, start, Clock.systemUTC()));
        }
        if (storageEvents) {
            relays.add(new OutboxRelay("storage_events", new StorageEventsOutboxSource(storageEventsDao, source),
                    publisher, client, statestore, batchSize, Duration.ofMillis(storageSettleMillis), start,
                    Clock.systemUTC()));
        }
        return new DaprEventRelays(relays, Duration.ofMillis(intervalMillis));
    }
}
