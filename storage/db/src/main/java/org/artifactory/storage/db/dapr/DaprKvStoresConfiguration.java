package org.artifactory.storage.db.dapr;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.state.DaprKvTable;
import org.artifactory.spring.ConditionalOnExpression;
import org.artifactory.storage.db.fs.dao.ConfigsStore;
import org.artifactory.storage.db.keys.dao.TrustedKeysStore;
import org.artifactory.storage.db.monitor.SystemStatesStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.time.Duration;

/**
 * Moves KV-shaped tables onto a Dapr state store, one table per switch (docs/dapr-migration.md, S7). Every switch
 * defaults to {@code jdbc}, and with all of them at {@code jdbc} this configuration registers nothing:
 * <ul>
 *     <li>{@code artifactory.configs.store=dapr}: {@code configs} ({@link DaprConfigsStore});</li>
 *     <li>{@code artifactory.systemStates.store=dapr}: {@code system_states} ({@link DaprSystemStatesStore});</li>
 *     <li>{@code artifactory.trustedKeys.store=dapr}: {@code trusted_keys} ({@link DaprTrustedKeysStore}).</li>
 * </ul>
 * A selected Dapr store is {@link Primary}, so the services that depend on the store interface get it instead of
 * the JDBC DAO (which stays registered, for tests and for a copy to the new store).
 * <p>
 * Shared properties: {@code artifactory.dapr.state.store} (the state store component, default {@code statestore};
 * it must support transactions), {@code artifactory.dapr.endpoint} (the sidecar's HTTP endpoint; default from
 * {@code DAPR_HTTP_ENDPOINT} or {@code DAPR_HTTP_PORT}, as injected by the Dapr sidecar) and
 * {@code artifactory.dapr.timeoutSeconds} (default 10).
 * <p>
 * Switching a table does not copy its rows: the Dapr store starts empty (the JDBC rows stay where they are).
 */
@Configuration
@ConditionalOnExpression(DaprKvStoresConfiguration.ANY_DAPR)
public class DaprKvStoresConfiguration {

    static final String CONFIGS_DAPR = "'${artifactory.configs.store:jdbc}' == 'dapr'";
    static final String SYSTEM_STATES_DAPR = "'${artifactory.systemStates.store:jdbc}' == 'dapr'";
    static final String TRUSTED_KEYS_DAPR = "'${artifactory.trustedKeys.store:jdbc}' == 'dapr'";
    static final String ANY_DAPR = CONFIGS_DAPR + " || " + SYSTEM_STATES_DAPR + " || " + TRUSTED_KEYS_DAPR;

    @Bean
    public DaprClient daprStateClient(@Value("${artifactory.dapr.endpoint:}") String endpoint,
            @Value("${artifactory.dapr.timeoutSeconds:10}") long timeoutSeconds) {
        return HttpDaprClient.fromEnvironment(System.getenv(), endpoint, Duration.ofSeconds(timeoutSeconds));
    }

    @Bean
    @Primary
    @ConditionalOnExpression(CONFIGS_DAPR)
    public ConfigsStore daprConfigsStore(DaprClient daprStateClient,
            @Value("${artifactory.dapr.state.store:statestore}") String store) {
        return new DaprConfigsStore(new DaprKvTable(daprStateClient, store, DaprConfigsStore.TABLE));
    }

    @Bean
    @Primary
    @ConditionalOnExpression(SYSTEM_STATES_DAPR)
    public SystemStatesStore daprSystemStatesStore(DaprClient daprStateClient,
            @Value("${artifactory.dapr.state.store:statestore}") String store) {
        return new DaprSystemStatesStore(daprStateClient, store);
    }

    @Bean
    @Primary
    @ConditionalOnExpression(TRUSTED_KEYS_DAPR)
    public TrustedKeysStore daprTrustedKeysStore(DaprClient daprStateClient,
            @Value("${artifactory.dapr.state.store:statestore}") String store) {
        return new DaprTrustedKeysStore(new DaprKvTable(daprStateClient, store, DaprTrustedKeysStore.TABLE));
    }
}
