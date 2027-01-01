package org.artifactory.jfbus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.spring.ConditionalOnExpression;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Wires {@link DaprUemV2Publisher} when UEM v2 is on ({@code artifactory.uemv2.publisher.enabled=true}) and its
 * transport is Dapr ({@code artifactory.uemv2.publisher.transport=dapr}); JFBus is not needed then. The default
 * transport stays {@code jfbus} ({@link UemV2PublisherConfiguration}), and with UEM v2 off the no-op publisher
 * ({@link DisabledUemV2PublisherConfiguration}) is used as before.
 * <p>
 * Properties: {@code artifactory.uemv2.dapr.pubsub} (the pub/sub component, default {@code pubsub}),
 * {@code artifactory.uemv2.dapr.endpoint} (the sidecar's HTTP endpoint; default from {@code DAPR_HTTP_ENDPOINT} or
 * {@code DAPR_HTTP_PORT}, as injected by the Dapr sidecar) and {@code artifactory.uemv2.dapr.timeoutSeconds}
 * (default 10).
 */
@Configuration
@ConditionalOnExpression(DaprUemV2PublisherConfiguration.ENABLED_EXPRESSION)
public class DaprUemV2PublisherConfiguration {

    static final String DAPR_TRANSPORT = "'${artifactory.uemv2.publisher.transport:jfbus}' == 'dapr'";
    static final String ENABLED_EXPRESSION = "${artifactory.uemv2.publisher.enabled:false} && " + DAPR_TRANSPORT;

    @Bean
    public UemV2Publisher daprUemV2Publisher(@Value("${artifactory.uemv2.dapr.pubsub:pubsub}") String pubsub,
            @Value("${artifactory.uemv2.dapr.endpoint:}") String endpoint,
            @Value("${artifactory.uemv2.dapr.timeoutSeconds:10}") long timeoutSeconds) {
        HttpDaprClient client = HttpDaprClient.fromEnvironment(System.getenv(), endpoint,
                Duration.ofSeconds(timeoutSeconds));
        ObjectMapper dataMapper = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return new DaprUemV2Publisher(new DaprEventPublisher(client, pubsub, dataMapper));
    }
}
