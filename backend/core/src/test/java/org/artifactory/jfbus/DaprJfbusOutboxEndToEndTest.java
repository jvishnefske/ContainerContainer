package org.artifactory.jfbus;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.artifactory.api.context.ArtifactoryContext;
import org.artifactory.api.context.ArtifactoryContextThreadBinder;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.pubsub.DaprEventPublisher;
import org.artifactory.security.access.AccessService;
import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.jfrog.access.common.ServiceId;
import org.jfrog.eventing.facade.Message;
import org.jfrog.eventing.facade.TopicId;
import org.jfrog.eventing.jfbus.outbox.bridge.DatabaseType;
import org.jfrog.eventing.jfbus.outbox.bridge.OutboxDatabaseBridge;
import org.jfrog.eventing.jfbus.outbox.bridge.ResultSetExtractor;
import org.jfrog.eventing.jfbus.outbox.bridge.SingleTenantAppBridgeProvider;
import org.jfrog.eventing.jfbus.outbox.dao.OutboxSqlConstants;
import org.jfrog.eventing.jfbus.outbox.processor.OutboxOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S3 end to end: {@link JfbusEventingService} -> {@link DaprEventingFacade} -> JFrog's JDBC outbox (a real
 * {@link OutboxOperator} on embedded Derby) -> {@link DaprOutboxRelay} -> {@link DaprJfbusEventsApi} -> HTTP to a
 * stub sidecar that records {@code POST /v1.0/publish/<pubsub>/<topic>}. Only the network edge is stubbed.
 */
class DaprJfbusOutboxEndToEndTest extends ArtifactoryHomeBoundJUnitTest {

    private static final TopicId REPO_CUD = new TopicId("artifactory", "repo_cud");

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<Published> published = new CopyOnWriteArrayList<>();
    private final AtomicInteger publishStatus = new AtomicInteger(204);
    private HttpServer sidecar;
    private Connection db;
    private OutboxOperator operator;
    private DaprEventingFacade facade;
    private JfbusEventingService service;

    record Published(String path, String query, byte[] body) {
    }

    @BeforeEach
    void setUp() throws Exception {
        sidecar = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        sidecar.createContext("/v1.0/publish/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            int status = publishStatus.get();
            if (status < 300) {
                published.add(new Published(exchange.getRequestURI().getPath(), exchange.getRequestURI().getQuery(),
                        body));
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        sidecar.createContext("/v1.0/healthz", exchange -> {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        sidecar.start();
        URI endpoint = URI.create("http://127.0.0.1:" + sidecar.getAddress().getPort());

        db = DriverManager.getConnection("jdbc:derby:memory:outbox" + UUID.randomUUID() + ";create=true");
        DaprJfbusEventsApi api = new DaprJfbusEventsApi(new DaprEventPublisher(
                new HttpDaprClient(endpoint, null, Duration.ofSeconds(5)), "pubsub", mapper));
        operator = DaprJfbusOutboxConfiguration.newOperator(api,
                new SingleTenantAppBridgeProvider(() -> new DerbyBridge(db)), 100, 1);
        operator.initializeSchema(null);
        facade = new DaprEventingFacade(api, () -> operator);

        ArtifactoryContext context = mock(ArtifactoryContext.class);
        AccessService accessService = mock(AccessService.class);
        ServiceId serviceId = mock(ServiceId.class);
        when(serviceId.getFormattedName()).thenReturn("jfrt@01");
        when(accessService.getArtifactoryServiceId()).thenReturn(serviceId);
        when(context.getArtifactoryHome()).thenReturn(getOrCreateArtifactoryHomeStub());
        when(context.beanForType(AccessService.class)).thenReturn(accessService);
        ArtifactoryContextThreadBinder.bind(context);
        service = new JfbusEventingService(java.util.Optional.of(facade));
    }

    @AfterEach
    void tearDown() throws SQLException {
        ArtifactoryContextThreadBinder.unbind();
        sidecar.stop(0);
        db.close();
    }

    private static Map<String, String> uemV1Headers(String id) {
        Map<String, String> headers = new HashMap<>();
        headers.put(JfbusConstants.HEADER_SPEC_VERSION, "1.0");
        headers.put(JfbusConstants.HEADER_ID, id);
        headers.put(JfbusConstants.HEADER_TYPE, "artifactory.repository.created");
        headers.put(JfbusConstants.HEADER_SOURCE, "artifactory://jfrt@01");
        headers.put(JfbusConstants.HEADER_TIME, "2027-01-01T00:00:00Z");
        headers.put(JfbusConstants.HEADER_SUBJECT, "repos/libs-release");
        headers.put(JfbusConstants.HEADER_CONTENT_TYPE, "application/json");
        return headers;
    }

    private void send(String id) throws Exception {
        service.sendEventBlocking(REPO_CUD, "repos/libs-release",
                "{\"repoKey\":\"libs-release\"}".getBytes(StandardCharsets.UTF_8), uemV1Headers(id));
    }

    private int pendingRows() throws SQLException {
        String sql = "SELECT COUNT(*) FROM " + OutboxSqlConstants.buildTableName("artifactory");
        try (PreparedStatement ps = db.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void anEventWaitsInTheOutboxTableUntilTheRelayPublishesItOnce() throws Exception {
        assertThat(JfbusEventingService.IS_OUTBOX_ENABLED).isTrue();
        send("e-1");

        assertThat(published).isEmpty();
        assertThat(pendingRows()).isEqualTo(1);

        DaprOutboxRelay relay = new DaprOutboxRelay(operator, Duration.ofMillis(50), Duration.ofSeconds(5));
        assertThat(relay.flushOnce()).isEqualTo(1);
        assertThat(relay.flushOnce()).isZero();

        assertThat(published).hasSize(1);
        Published message = published.getFirst();
        assertThat(message.path()).isEqualTo("/v1.0/publish/pubsub/artifactory.repo_cud");
        assertThat(message.query()).isEqualTo("metadata.partitionKey=repos/libs-release");
        JsonNode event = mapper.readTree(message.body());
        assertThat(event.get("id").asText()).isEqualTo("e-1");
        assertThat(event.get("type").asText()).isEqualTo("artifactory.repository.created");
        assertThat(event.get("source").asText()).isEqualTo("artifactory://jfrt@01");
        assertThat(event.get("subject").asText()).isEqualTo("repos/libs-release");
        assertThat(event.get("time").asText()).isEqualTo("2027-01-01T00:00:00Z");
        assertThat(event.get("data")).isEqualTo(mapper.readTree("{\"repoKey\":\"libs-release\"}"));
    }

    @Test
    void aSidecarOutageKeepsTheEventInTheOutboxAndTheNextRunDeliversIt() throws Exception {
        DaprOutboxRelay relay = new DaprOutboxRelay(operator, Duration.ofMillis(50), Duration.ofSeconds(5));
        publishStatus.set(500);
        send("e-2");

        assertThat(relay.flushOnce()).isZero();
        assertThat(published).isEmpty();

        publishStatus.set(204);
        assertThat(relay.flushOnce()).isEqualTo(1);
        assertThat(published).hasSize(1);
        assertThat(mapper.readTree(published.getFirst().body()).get("id").asText()).isEqualTo("e-2");
        assertThat(relay.flushOnce()).isZero();
    }

    @Test
    void theStartedRelayDrainsTheOutboxOnItsOwn() throws Exception {
        DaprOutboxRelay relay = new DaprOutboxRelay(operator, Duration.ofMillis(20), Duration.ofSeconds(5));
        relay.start();
        relay.start();
        try {
            assertThat(relay.isRunning()).isTrue();
            send("e-3");
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (published.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(published).hasSize(1);
        } finally {
            relay.stop();
            relay.stop();
        }
        assertThat(relay.isRunning()).isFalse();
    }

    @Test
    void withoutTheOutboxProduceViaOutboxIsRefusedAndProducePublishesAtOnce() throws Exception {
        DaprEventingFacade direct = new DaprEventingFacade(
                new DaprJfbusEventsApi(new DaprEventPublisher(new HttpDaprClient(
                        URI.create("http://127.0.0.1:" + sidecar.getAddress().getPort()), null,
                        Duration.ofSeconds(5)), "pubsub", mapper)), () -> null);
        Message message = Message.builder().key("k").headers(uemV1Headers("e-4"))
                .payload("{}".getBytes(StandardCharsets.UTF_8)).build();

        assertThatThrownBy(() -> direct.produceViaOutbox(List.of(message), REPO_CUD))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("outbox is off");
        direct.produce(List.of(message), REPO_CUD);

        assertThat(published).hasSize(1);
        assertThat(mapper.readTree(published.getFirst().body()).get("id").asText()).isEqualTo("e-4");
        assertThat(pendingRows()).isZero();
    }

    @Test
    void aBrokenOutboxDoesNotStopTheRelay() throws SQLException {
        DaprOutboxRelay relay = new DaprOutboxRelay(operator, Duration.ofMillis(50), Duration.ofSeconds(5));
        db.close();

        assertThat(relay.flushOnce()).isZero();
    }

    /** {@link OutboxDatabaseBridge} over one auto-commit JDBC connection. */
    record DerbyBridge(Connection connection) implements OutboxDatabaseBridge {

        @Override
        public <T> T executeSelect(ResultSetExtractor<T> extractor, String sql, Object... params)
                throws SQLException {
            try (PreparedStatement ps = prepare(sql, params); ResultSet rs = ps.executeQuery()) {
                return extractor.extract(rs);
            }
        }

        @Override
        public int executeUpdate(String sql, Object... params) throws SQLException {
            try (PreparedStatement ps = prepare(sql, params)) {
                return ps.executeUpdate();
            }
        }

        @Override
        public int executeUpdateWithTimeout(int timeoutSec, String sql, Object... params) throws SQLException {
            return executeUpdate(sql, params);
        }

        @Override
        public void executeBatch(String sql, List<Object[]> batchParams) throws SQLException {
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                for (Object[] params : batchParams) {
                    bind(ps, params);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }

        @Override
        public DatabaseType getDatabaseType() {
            return DatabaseType.DERBY;
        }

        private PreparedStatement prepare(String sql, Object... params) throws SQLException {
            PreparedStatement ps = connection.prepareStatement(sql);
            bind(ps, params);
            return ps;
        }

        private static void bind(PreparedStatement ps, Object... params) throws SQLException {
            for (int i = 0; params != null && i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
        }
    }
}
