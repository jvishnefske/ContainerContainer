package org.artifactory.storage.db.dapr;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.storage.db.fs.dao.ConfigsDao;
import org.artifactory.storage.db.fs.dao.ConfigsStore;
import org.artifactory.storage.db.keys.dao.TrustedKeysDao;
import org.artifactory.storage.db.keys.dao.TrustedKeysStore;
import org.artifactory.storage.db.monitor.SystemStatesDao;
import org.artifactory.storage.db.monitor.SystemStatesStore;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** S7 switches: each table moves to Dapr only when its own switch says so; the JDBC DAOs stay the default. */
class DaprKvStoresConfigurationTest {

    /**
     * The JDBC DAOs, as component scanning registers them. Deliberately not a {@code @Configuration}: the DB test
     * contexts scan org.artifactory.storage.db, and a scanned configuration would replace their real DAOs by mocks.
     */
    static class JdbcDaos {
        @Bean
        ConfigsDao configsDao() {
            return mock(ConfigsDao.class);
        }

        @Bean
        SystemStatesDao systemStatesDao() {
            return mock(SystemStatesDao.class);
        }

        @Bean
        TrustedKeysDao trustedKeysDao() {
            return mock(TrustedKeysDao.class);
        }
    }

    private static AnnotationConfigApplicationContext context(Map<String, Object> properties) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        context.register(JdbcDaos.class, DaprKvStoresConfiguration.class);
        context.refresh();
        return context;
    }

    @Test
    void byDefaultEveryTableStaysOnJdbcAndNoSidecarClientExists() {
        try (AnnotationConfigApplicationContext context = context(Map.of())) {
            assertThat(context.getBean(ConfigsStore.class)).isInstanceOf(ConfigsDao.class);
            assertThat(context.getBean(SystemStatesStore.class)).isInstanceOf(SystemStatesDao.class);
            assertThat(context.getBean(TrustedKeysStore.class)).isInstanceOf(TrustedKeysDao.class);
            assertThat(context.getBeansOfType(DaprClient.class)).isEmpty();
        }
    }

    @Test
    void explicitJdbcIsTheDefault() {
        try (AnnotationConfigApplicationContext context = context(Map.of("artifactory.configs.store", "jdbc",
                "artifactory.systemStates.store", "jdbc", "artifactory.trustedKeys.store", "jdbc"))) {
            assertThat(context.getBeansOfType(DaprClient.class)).isEmpty();
            assertThat(context.getBean(ConfigsStore.class)).isInstanceOf(ConfigsDao.class);
        }
    }

    @Test
    void theConfigsSwitchMovesOnlyConfigs() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("artifactory.configs.store", "dapr");
        properties.put("artifactory.dapr.endpoint", "http://127.0.0.1:3999");
        properties.put("artifactory.dapr.state.store", "kv");
        try (AnnotationConfigApplicationContext context = context(properties)) {
            assertThat(context.getBean(ConfigsStore.class)).isInstanceOf(DaprConfigsStore.class);
            assertThat(context.getBean(SystemStatesStore.class)).isInstanceOf(SystemStatesDao.class);
            assertThat(context.getBean(TrustedKeysStore.class)).isInstanceOf(TrustedKeysDao.class);
            assertThat(((HttpDaprClient) context.getBean(DaprClient.class)).getBase())
                    .isEqualTo(URI.create("http://127.0.0.1:3999"));
        }
    }

    @Test
    void everySwitchOnMovesEveryTable() {
        try (AnnotationConfigApplicationContext context = context(Map.of("artifactory.configs.store", "dapr",
                "artifactory.systemStates.store", "dapr", "artifactory.trustedKeys.store", "dapr"))) {
            assertThat(context.getBean(ConfigsStore.class)).isInstanceOf(DaprConfigsStore.class);
            assertThat(context.getBean(SystemStatesStore.class)).isInstanceOf(DaprSystemStatesStore.class);
            assertThat(context.getBean(TrustedKeysStore.class)).isInstanceOf(DaprTrustedKeysStore.class);
            assertThat(context.getBeansOfType(DaprClient.class)).hasSize(1);
        }
    }

    @Test
    void theOtherSwitchesMoveTheirTablesAlone() {
        try (AnnotationConfigApplicationContext context = context(Map.of("artifactory.systemStates.store", "dapr"))) {
            assertThat(context.getBean(SystemStatesStore.class)).isInstanceOf(DaprSystemStatesStore.class);
            assertThat(context.getBean(ConfigsStore.class)).isInstanceOf(ConfigsDao.class);
        }
        try (AnnotationConfigApplicationContext context = context(Map.of("artifactory.trustedKeys.store", "dapr"))) {
            assertThat(context.getBean(TrustedKeysStore.class)).isInstanceOf(DaprTrustedKeysStore.class);
            assertThat(context.getBean(SystemStatesStore.class)).isInstanceOf(SystemStatesDao.class);
        }
    }
}
