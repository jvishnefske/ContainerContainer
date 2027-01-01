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
 * D4: the Dapr transport alone does not turn UEM v2 on: the no-op publisher stays.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = DaprUemV2PublisherTransportOffTest.AllPublisherConfigs.class)
@TestPropertySource(properties = {
        "artifactory.jfbus.working.mode=OFF",
        "artifactory.uemv2.publisher.transport=dapr"
})
class DaprUemV2PublisherTransportOffTest extends ArtifactoryHomeBoundJUnitTest {

    @Configuration
    @Import({UemV2PublisherConfiguration.class, DisabledUemV2PublisherConfiguration.class,
            DaprUemV2PublisherConfiguration.class})
    static class AllPublisherConfigs {
    }

    @Autowired
    ApplicationContext context;

    @Test
    void theNoOpPublisherStays() {
        assertThat(context.getBeansOfType(UemV2Publisher.class)).hasSize(1);
        assertThat(context.getBean(UemV2Publisher.class)).isInstanceOf(DisabledUemV2Publisher.class);
    }
}
