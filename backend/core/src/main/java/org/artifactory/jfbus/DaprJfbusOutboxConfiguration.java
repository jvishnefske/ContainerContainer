package org.artifactory.jfbus;

import lombok.extern.slf4j.Slf4j;
import org.artifactory.jfbus.outbox.ArtifactoryOutboxDatabaseBridge;
import org.artifactory.spring.ConditionalOnExpression;
import org.artifactory.spring.ContextCreationListener;
import org.artifactory.storage.db.DbService;
import org.artifactory.storage.db.util.ArtifactoryJdbcHelper;
import org.jfrog.eventing.jfbus.outbox.bridge.OutboxAppBridgeProvider;
import org.jfrog.eventing.jfbus.outbox.bridge.SingleTenantAppBridgeProvider;
import org.jfrog.eventing.jfbus.outbox.dao.OutboxSqlConstants;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperatorConfig;
import org.jfrog.eventing.jfbus.producer.ProducerRegistration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * The JDBC outbox of JFBus over Dapr ({@link DaprJfbusConfiguration} plus {@code artifactory.jfbus.use.outbox.enabled},
 * on by default): the same outbox table and JFrog {@link OutboxOperator} as the JFBus transport
 * ({@code JfbusOutboxConfiguration}, which steps aside), with {@link DaprJfbusEventsApi} as the operator's events API
 * and {@link DaprOutboxRelay} in place of the broker-coordinated job scheduler. Dapr's own outbox is not used: it
 * needs the business data in a Dapr state store, and Artifactory's data is in JDBC tables.
 * <p>
 * Properties: {@code artifactory.jfbus.outbox.batch.size} (default 100, as for JFBus),
 * {@code artifactory.jfbus.dapr.outbox.intervalMillis} (relay period, default 1000),
 * {@code artifactory.jfbus.dapr.outbox.maxRetries} (in-run publish retries per batch, default 3).
 */
@Slf4j
@Configuration
@ConditionalOnExpression(DaprJfbusConfiguration.ENABLED_EXPRESSION
        + " and '${artifactory.jfbus.use.outbox.enabled:true}' == 'true'")
public class DaprJfbusOutboxConfiguration {

    /** Null tenant: single-tenant schema, one shared outbox table (as {@code JfbusOutboxConfiguration}). */
    private static final String SINGLE_TENANT_SCHEMA_TENANT_ID = null;

    @Bean
    OutboxAppBridgeProvider daprOutboxAppBridgeProvider(ArtifactoryJdbcHelper jdbcHelper, DbService dbService) {
        ArtifactoryOutboxDatabaseBridge bridge =
                new ArtifactoryOutboxDatabaseBridge(jdbcHelper, dbService.getDatabaseType());
        return new SingleTenantAppBridgeProvider(() -> bridge);
    }

    @Bean
    OutboxOperator daprOutboxOperator(DaprJfbusEventsApi daprJfbusEventsApi,
            OutboxAppBridgeProvider daprOutboxAppBridgeProvider,
            @Value("${artifactory.jfbus.outbox.batch.size:100}") int batchSize,
            @Value("${artifactory.jfbus.dapr.outbox.maxRetries:3}") int maxRetries) {
        OutboxOperator operator = newOperator(daprJfbusEventsApi, daprOutboxAppBridgeProvider, batchSize, maxRetries);
        operator.initializeSchema(SINGLE_TENANT_SCHEMA_TENANT_ID);
        log.info("JFBus outbox relays to Dapr pub/sub '{}' (batch size {})",
                daprJfbusEventsApi.publisher().getPubsub(), batchSize);
        return operator;
    }

    /**
     * The outbox operator over {@code bridgeProvider} that flushes through {@code eventsApi}. Dapr pub/sub has no
     * producer registration, so every topic gets the same local registration.
     */
    static OutboxOperator newOperator(DaprJfbusEventsApi eventsApi, OutboxAppBridgeProvider bridgeProvider,
            int batchSize, int maxRetries) {
        OutboxOperatorConfig config = OutboxOperatorConfig.builder()
                .batchSize(batchSize)
                .maxRetries(maxRetries)
                .retryBackoff(Duration.ofMillis(200))
                .maxRetryBackoff(Duration.ofSeconds(5))
                .tableName(OutboxSqlConstants.buildTableName("artifactory"))
                .build();
        ProducerRegistration local = new ProducerRegistration(0L, 0, 1);
        return new OutboxOperator(eventsApi, config, (namespace, topic, tenant) -> local, bridgeProvider);
    }

    @Bean(destroyMethod = "stop")
    DaprOutboxRelay daprOutboxRelay(OutboxOperator daprOutboxOperator,
            @Value("${artifactory.jfbus.dapr.outbox.intervalMillis:1000}") long intervalMillis) {
        return new DaprOutboxRelay(daprOutboxOperator, Duration.ofMillis(intervalMillis), Duration.ofSeconds(30));
    }

    @Bean
    // start after context creation, like the JFBus outbox scheduler: the database is ready then
    ContextCreationListener daprOutboxRelayContextCreationListener(DaprOutboxRelay daprOutboxRelay) {
        return daprOutboxRelay::start;
    }

    @Bean(destroyMethod = "stop")
    // same property and default as ConstantValues.jfbusOutboxPartitionLifecycleIntervalMinutes
    OutboxPartitionLifecycleManager daprOutboxPartitionLifecycleManager(OutboxOperator daprOutboxOperator,
            @Value("${artifactory.jfbus.outbox.partition.lifecycle.interval.minutes:30}") long intervalMinutes) {
        return new OutboxPartitionLifecycleManager(daprOutboxOperator, intervalMinutes);
    }

    @Bean
    ContextCreationListener daprOutboxPartitionLifecycleContextCreationListener(
            OutboxPartitionLifecycleManager daprOutboxPartitionLifecycleManager) {
        return daprOutboxPartitionLifecycleManager::start;
    }
}
