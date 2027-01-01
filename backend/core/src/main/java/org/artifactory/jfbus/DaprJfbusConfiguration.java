package org.artifactory.jfbus;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.spring.ConditionalOnExpression;
import org.jfrog.eventing.facade.EventingFacade;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * JFBus over Dapr pub/sub (S3 in docs/dapr-migration.md): with JFBus on ({@code artifactory.jfbus.working.mode} not
 * {@code OFF}) and {@code artifactory.jfbus.transport=dapr}, the {@link EventingFacade} behind
 * {@link JfbusEventingService} is {@link DaprEventingFacade} instead of the JFBus broker client
 * ({@code JfbusConfiguration}, which steps aside), so UEM v1, repo CUD and the other JFBus producers publish to the
 * Dapr pub/sub component. With the outbox on (the default) {@link DaprJfbusOutboxConfiguration} keeps the JDBC outbox
 * as the delivery guarantee. The default transport stays {@code jfbus}.
 * <p>
 * Properties: {@code artifactory.jfbus.dapr.pubsub} (the pub/sub component, default {@code pubsub}),
 * {@code artifactory.jfbus.dapr.endpoint} (the sidecar's HTTP endpoint; default from {@code DAPR_HTTP_ENDPOINT} or
 * {@code DAPR_HTTP_PORT}, as injected by the Dapr sidecar) and {@code artifactory.jfbus.dapr.timeoutSeconds}
 * (default 10).
 */
@Configuration
@ConditionalOnExpression(DaprJfbusConfiguration.ENABLED_EXPRESSION)
public class DaprJfbusConfiguration {

    static final String DAPR_TRANSPORT = "'${artifactory.jfbus.transport:jfbus}' == 'dapr'";
    static final String ENABLED_EXPRESSION = "'${artifactory.jfbus.working.mode:OFF}' != 'OFF' and " + DAPR_TRANSPORT;

    @Bean
    DaprJfbusEventsApi daprJfbusEventsApi(@Value("${artifactory.jfbus.dapr.pubsub:pubsub}") String pubsub,
            @Value("${artifactory.jfbus.dapr.endpoint:}") String endpoint,
            @Value("${artifactory.jfbus.dapr.timeoutSeconds:10}") long timeoutSeconds) {
        HttpDaprClient client = HttpDaprClient.fromEnvironment(System.getenv(), endpoint,
                Duration.ofSeconds(timeoutSeconds));
        return new DaprJfbusEventsApi(new DaprEventPublisher(client, pubsub, new ObjectMapper()));
    }

    @Bean
    EventingFacade daprEventingFacade(DaprJfbusEventsApi daprJfbusEventsApi, ObjectProvider<OutboxOperator> outbox) {
        return new DaprEventingFacade(daprJfbusEventsApi, outbox::getIfAvailable);
    }
}
