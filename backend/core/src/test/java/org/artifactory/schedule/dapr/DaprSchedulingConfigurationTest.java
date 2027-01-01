package org.artifactory.schedule.dapr;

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

/** S12.3: with {@code artifactory.scheduler.transport=dapr} the Dapr scheduling seam exists (no sidecar needed yet). */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = DaprSchedulingConfigurationTest.Config.class)
@TestPropertySource(properties = {
        "artifactory.scheduler.transport=dapr",
        "artifactory.scheduler.dapr.appPort=0",
        "artifactory.scheduler.dapr.endpoint=http://127.0.0.1:1",
        "artifactory.scheduler.dapr.leaseSeconds=60"
})
class DaprSchedulingConfigurationTest extends ArtifactoryHomeBoundJUnitTest {

    @Configuration
    @Import(DaprSchedulingConfiguration.class)
    static class Config {
    }

    @Autowired
    ApplicationContext context;

    @Test
    void theDaprSchedulingSeamExists() {
        assertThat(context.getBeansOfType(DaprScheduledWorkflows.class)).hasSize(1);
    }
}
