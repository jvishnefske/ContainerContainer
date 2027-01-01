package org.artifactory.jfbus;

import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D4: with UEM v2 on and {@code artifactory.uemv2.publisher.transport=dapr} the Dapr publisher is the only
 * {@link UemV2Publisher}, and it needs no JFBus.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = DaprUemV2PublisherConfigurationTest.AllPublisherConfigs.class)
@TestPropertySource(properties = {
        "artifactory.jfbus.working.mode=OFF",
        "artifactory.uemv2.publisher.enabled=true",
        "artifactory.uemv2.publisher.transport=dapr",
        "artifactory.uemv2.dapr.pubsub=events",
        "artifactory.uemv2.dapr.endpoint=http://127.0.0.1:1"
})
class DaprUemV2PublisherConfigurationTest extends ArtifactoryHomeBoundJUnitTest {

    @Configuration
    @Import({UemV2PublisherConfiguration.class, DisabledUemV2PublisherConfiguration.class,
            DaprUemV2PublisherConfiguration.class})
    static class AllPublisherConfigs {
    }

    @Autowired
    ApplicationContext context;

    @Test
    void theDaprPublisherIsTheOnlyPublisherAndNeedsNoJfbus() {
        assertThat(context.getBeansOfType(UemV2Publisher.class)).hasSize(1);
        UemV2Publisher publisher = context.getBean(UemV2Publisher.class);
        assertThat(publisher).isInstanceOf(DaprUemV2Publisher.class);
        // the sidecar is unreachable here: publishing must still not throw
        publisher.publish(UemV2PublishRequest.builder().source("s").type("t").subject("x").dataSchema("d")
                .entityType("repository").data("payload").build());
    }
}
