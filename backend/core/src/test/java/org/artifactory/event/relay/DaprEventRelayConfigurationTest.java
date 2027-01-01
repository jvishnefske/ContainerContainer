package org.artifactory.event.relay;

import org.artifactory.dapr.relay.OutboxRelay;
import org.artifactory.storage.db.DbService;
import org.artifactory.storage.db.event.dao.StorageEventsDao;
import org.artifactory.storage.event.EventsService;
import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** D6: the event table relays exist only when switched on, one per selected table. */
class DaprEventRelayConfigurationTest {

    @Configuration
    @Import(DaprEventRelayConfiguration.class)
    static class WithTables {
        @Bean
        EventsService eventsService() {
            return mock(EventsService.class);
        }

        @Bean
        StorageEventsDao storageEventsDao() {
            return mock(StorageEventsDao.class);
        }

        /** The DAO mock keeps its {@code @Autowired} setter, so the container still injects it. */
        @Bean
        DbService dbService() {
            return mock(DbService.class);
        }
    }

    @Nested
    @ExtendWith(SpringExtension.class)
    @ContextConfiguration(classes = WithTables.class)
    @TestPropertySource(properties = {
            "artifactory.dapr.eventRelay.enabled=true",
            "artifactory.dapr.eventRelay.endpoint=http://127.0.0.1:1",
            "artifactory.dapr.eventRelay.startFrom=earliest"
    })
    class On extends ArtifactoryHomeBoundJUnitTest {
        @Autowired
        ApplicationContext context;

        @Test
        void bothTablesAreRelayed() {
            assertThat(context.getBean(DaprEventRelays.class).getRelays()).extracting(OutboxRelay::getName)
                    .containsExactly("node_events", "storage_events");
        }
    }

    @Nested
    @ExtendWith(SpringExtension.class)
    @ContextConfiguration(classes = WithTables.class)
    @TestPropertySource(properties = {
            "artifactory.dapr.eventRelay.enabled=true",
            "artifactory.dapr.eventRelay.endpoint=http://127.0.0.1:1",
            "artifactory.dapr.eventRelay.nodeEvents.enabled=false"
    })
    class StorageOnly extends ArtifactoryHomeBoundJUnitTest {
        @Autowired
        ApplicationContext context;

        @Test
        void onlyStorageEventsAreRelayed() {
            assertThat(context.getBean(DaprEventRelays.class).getRelays()).extracting(OutboxRelay::getName)
                    .containsExactly("storage_events");
        }
    }

    @Nested
    @ExtendWith(SpringExtension.class)
    @ContextConfiguration(classes = WithTables.class)
    class OffByDefault extends ArtifactoryHomeBoundJUnitTest {
        @Autowired
        ApplicationContext context;

        @Test
        void thereIsNoRelay() {
            assertThat(context.getBeansOfType(DaprEventRelays.class)).isEmpty();
        }
    }
}
