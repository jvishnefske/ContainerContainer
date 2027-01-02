package org.artifactory.jfbus;

import org.artifactory.storage.db.DbService;
import org.artifactory.storage.db.util.ArtifactoryJdbcHelper;
import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.jfrog.eventing.facade.EventingFacade;
import org.jfrog.eventing.jfbus.client.JfbusBrokerClient;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator;
import org.jfrog.storage.DbType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.sql.ResultSet;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S3: {@code artifactory.jfbus.transport} selects exactly one JFBus transport. With {@code dapr} the JFBus broker
 * configurations step aside (they would fail this context: their dependencies are not defined here) and
 * {@link DaprEventingFacade} is the only {@link EventingFacade}; the outbox follows
 * {@code artifactory.jfbus.use.outbox.enabled}. The default stays JFBus.
 */
class DaprJfbusConfigurationTest {

    @Configuration
    @Import({JfbusConfiguration.class, JfbusOutboxConfiguration.class, DaprJfbusConfiguration.class,
            DaprJfbusOutboxConfiguration.class})
    static class AllTransports {

        @Bean
        ArtifactoryJdbcHelper jdbcHelper() throws SQLException {
            ArtifactoryJdbcHelper jdbcHelper = mock(ArtifactoryJdbcHelper.class);
            ResultSet empty = mock(ResultSet.class);
            when(jdbcHelper.executeSelectForSmallResults(anyString(), any(Object[].class))).thenReturn(empty);
            return jdbcHelper;
        }

        @Bean
        DbService dbService() {
            DbService dbService = mock(DbService.class);
            when(dbService.getDatabaseType()).thenReturn(DbType.DERBY);
            return dbService;
        }
    }

    @Configuration
    @Import({DaprJfbusConfiguration.class, DaprJfbusOutboxConfiguration.class})
    static class DaprOnly {
    }

    @Nested
    @ExtendWith(SpringExtension.class)
    @ContextConfiguration(classes = AllTransports.class)
    @TestPropertySource(properties = {
            "artifactory.jfbus.working.mode=ACTIVE",
            "artifactory.jfbus.transport=dapr",
            "artifactory.jfbus.use.outbox.enabled=false",
            "artifactory.jfbus.dapr.endpoint=http://127.0.0.1:1"
    })
    class DaprWithoutOutbox extends ArtifactoryHomeBoundJUnitTest {

        @Autowired
        ApplicationContext context;

        @Test
        void theDaprFacadeIsTheOnlyFacadeAndNoOutboxRuns() {
            assertThat(context.getBeansOfType(EventingFacade.class)).hasSize(1);
            assertThat(context.getBean(EventingFacade.class)).isInstanceOf(DaprEventingFacade.class);
            assertThat(context.getBeansOfType(JfbusBrokerClient.class)).isEmpty();
            assertThat(context.getBeansOfType(OutboxOperator.class)).isEmpty();
            assertThat(context.getBeansOfType(DaprOutboxRelay.class)).isEmpty();
        }
    }

    @Nested
    @ExtendWith(SpringExtension.class)
    @ContextConfiguration(classes = AllTransports.class)
    @TestPropertySource(properties = {
            "artifactory.jfbus.working.mode=SHADOW",
            "artifactory.jfbus.transport=dapr",
            "artifactory.jfbus.dapr.endpoint=http://127.0.0.1:1"
    })
    class DaprWithTheDefaultOutbox extends ArtifactoryHomeBoundJUnitTest {

        @Autowired
        ApplicationContext context;

        @Test
        void theJdbcOutboxRelaysThroughDapr() {
            assertThat(context.getBean(EventingFacade.class)).isInstanceOf(DaprEventingFacade.class);
            assertThat(context.getBeansOfType(OutboxOperator.class)).hasSize(1);
            assertThat(context.getBean(DaprOutboxRelay.class).isRunning()).isFalse();
            assertThat(context.getBeansOfType(JfbusBrokerClient.class)).isEmpty();
        }
    }

    @Nested
    @ExtendWith(SpringExtension.class)
    @ContextConfiguration(classes = DaprOnly.class)
    @TestPropertySource(properties = "artifactory.jfbus.working.mode=ACTIVE")
    class DefaultTransport extends ArtifactoryHomeBoundJUnitTest {

        @Autowired
        ApplicationContext context;

        @Test
        void isJfbusSoNoDaprBeansExist() {
            assertThat(context.getBeansOfType(EventingFacade.class)).isEmpty();
            assertThat(context.getBeansOfType(DaprJfbusEventsApi.class)).isEmpty();
        }
    }

    @Nested
    @ExtendWith(SpringExtension.class)
    @ContextConfiguration(classes = DaprOnly.class)
    @TestPropertySource(properties = {"artifactory.jfbus.working.mode=OFF", "artifactory.jfbus.transport=dapr"})
    class JfbusOff extends ArtifactoryHomeBoundJUnitTest {

        @Autowired
        ApplicationContext context;

        @Test
        void turnsTheDaprTransportOffToo() {
            assertThat(context.getBeansOfType(EventingFacade.class)).isEmpty();
        }
    }
}
