package org.artifactory.schedule.dapr;

import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import static org.assertj.core.api.Assertions.assertThat;

/** S12.3: without {@code artifactory.scheduler.transport} no Dapr scheduling exists; Quartz schedules as before. */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = DaprSchedulingConfigurationTest.Config.class)
class DaprSchedulingDefaultTransportTest extends ArtifactoryHomeBoundJUnitTest {

    @Autowired
    ApplicationContext context;

    @Test
    void quartzStaysTheDefault() {
        assertThat(context.getBeansOfType(DaprScheduledWorkflows.class)).isEmpty();
    }
}
