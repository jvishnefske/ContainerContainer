package org.artifactory.dapr.binstore;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.DaprJob;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.InMemoryDaprClient;
import org.artifactory.dapr.StateEntry;
import org.jfrog.storage.binstore.common.BinaryElementImpl;
import org.jfrog.storage.binstore.common.BinaryElementRequestImpl;
import org.jfrog.storage.binstore.config.model.Param;
import org.jfrog.storage.binstore.config.model.ProviderMetaData;
import org.jfrog.storage.binstore.exceptions.BinaryNotFoundException;
import org.jfrog.storage.binstore.exceptions.BinaryStorageException;
import org.jfrog.storage.binstore.ifc.model.BinaryElement;
import org.jfrog.storage.binstore.ifc.model.BinaryElementState;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistry;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistryFactory;
import org.jfrog.storage.binstore.providers.base.BinaryProviderBase;
import org.jfrog.storage.binstore.providers.base.BinaryProviderCallback;
import org.jfrog.storage.binstore.providers.builder.BinaryProviderFactory;
import org.jfrog.storage.binstore.providers.tools.BinaryProviderClassScanner;
import org.jfrog.storage.binstore.tenants.StorageTenantProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * D2: binarystore.xml {@code type="dapr"} selects {@link DaprBinaryProvider}, built by binary-store-core's own factory
 * and class scanner, storing through {@link org.artifactory.dapr.HttpDaprClient} against a fake daprd over HTTP.
 */
class DaprBinaryProviderTest {

    private static final int CHUNK = 64 * 1024;

    private InMemoryDaprClient backend;
    private FakeDaprdServer daprd;

    @BeforeEach
    void start() throws IOException {
        backend = new InMemoryDaprClient();
        daprd = new FakeDaprdServer(backend);
    }

    @AfterEach
    void stop() {
        daprd.close();
    }

    @Test
    void daprIsABinaryProviderTypeOfTheBinaryStore() {
        assertThat(BinaryProviderClassScanner.loadProvidersMap())
                .containsEntry("dapr", DaprBinaryProvider.class)
                .containsKey("file-system");
        assertThat(provider(Map.of())).isInstanceOf(DaprBinaryProvider.class)
                .extracting(BinaryProviderBase::getType).isEqualTo("dapr");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, CHUNK - 1, CHUNK, 3 * CHUNK + 5})
    void contentRoundTripsInChunks(int size) throws Exception {
        DaprBinaryProvider provider = provider(Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(size);

        BinaryElement element = provider.addStream(new TestBinaryStream(content));

        String sha1 = TestBinaryStream.sha1Of(content);
        assertThat(element.getSha1()).isEqualTo(sha1);
        assertThat(element.getLength()).isEqualTo(size);
        assertThat(provider.exists(request(sha1)).fromProvider(provider.getId()).state())
                .isEqualTo(BinaryElementState.PRESENT);
        try (InputStream in = provider.getStream(request(sha1))) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        assertThat(backend.bindingObjects("blobs")).hasSize((size + CHUNK - 1) / CHUNK);
        assertThat(backend.stateKeys("statestore")).containsExactly("blob-" + sha1);
    }

    @Test
    void theDefaultChunkSizeKeepsEveryRequestUnderTheSidecarBodyLimit() throws Exception {
        DaprBinaryProvider provider = provider(Map.of());
        byte[] content = random(5 * 1024 * 1024 + 17);

        provider.addStream(new TestBinaryStream(content));

        try (InputStream in = provider.getStream(request(TestBinaryStream.sha1Of(content)))) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        assertThat(backend.bindingObjects("blobs")).hasSize(6);
        assertThat(daprd.requests()).allSatisfy(r -> assertThat(r.body().length).isLessThan(FakeDaprdServer.MAX_BODY));
    }

    @Test
    void aSecondUploadOfTheSameContentKeepsTheFirstAndDropsItsOwnChunks() throws Exception {
        DaprBinaryProvider provider = provider(Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(2 * CHUNK);
        provider.addStream(new TestBinaryStream(content));
        String record = backend.getState("statestore", "blob-" + TestBinaryStream.sha1Of(content)).orElseThrow()
                .valueJson();

        BinaryElement again = provider.addStream(new TestBinaryStream(content));

        assertThat(again.getSha1()).isEqualTo(TestBinaryStream.sha1Of(content));
        assertThat(backend.getState("statestore", "blob-" + again.getSha1()).orElseThrow().valueJson())
                .isEqualTo(record);
        assertThat(backend.bindingObjects("blobs")).hasSize(2);
    }

    @Test
    void deleteRemovesTheRecordAndTheChunksThenAsksTheNextProvider() throws Exception {
        DaprBinaryProvider provider = provider(Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(CHUNK + 1);
        String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();

        assertThat(provider.delete(request(sha1))).isTrue();

        assertThat(backend.stateKeys("statestore")).isEmpty();
        assertThat(backend.bindingObjects("blobs")).isEmpty();
        assertThat(provider.exists(request(sha1)).exists()).isFalse();
        assertThat(provider.delete(request(sha1))).isTrue();
    }

    @Test
    void anAbsentBinaryIsLookedUpInTheNextProvider() {
        DaprBinaryProvider provider = provider(Map.of());
        String sha1 = "0".repeat(40);

        assertThat(provider.exists(request(sha1)).fromProvider(provider.getId()).state())
                .isEqualTo(BinaryElementState.NOT_PRESENT);
        assertThatThrownBy(() -> provider.getStream(request(sha1))).isInstanceOf(BinaryNotFoundException.class);
    }

    @Test
    void parametersNameTheComponentsKeysAndWriteMetadata() throws Exception {
        Map<String, String> params = new HashMap<>();
        params.put("stateStore", "meta");
        params.put("binding", "s3");
        params.put("keyMetadata", "key");
        params.put("keyPrefix", "cc/");
        params.put("createMetadata", "decodeBase64=true, contentType = application/octet-stream,");
        InMemoryDaprClient s3 = new InMemoryDaprClient("key");
        try (FakeDaprdServer s3daprd = new FakeDaprdServer(s3)) {
            params.put("daprHttpEndpoint", s3daprd.endpoint().toString());
            DaprBinaryProvider provider = provider(params);
            byte[] content = random(10);

            String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();

            assertThat(s3.stateKeys("meta")).containsExactly("cc/blob-" + sha1);
            assertThat(s3.bindingObjects("s3")).singleElement().asString().startsWith("cc/").endsWith(".0");
            String create = s3daprd.requests().stream().filter(r -> r.path().equals("/v1.0/bindings/s3"))
                    .findFirst().orElseThrow().bodyAsString();
            assertThat(create).contains("\"decodeBase64\":\"true\"")
                    .contains("\"contentType\":\"application/octet-stream\"");
            try (InputStream in = provider.getStream(request(sha1))) {
                assertThat(in.readAllBytes()).isEqualTo(content);
            }
        }
    }

    @Test
    void invalidParametersFailAtInitialisation() {
        assertThatThrownBy(() -> provider(Map.of("chunkSize", "0")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("chunkSize must be positive");
        assertThatThrownBy(() -> provider(Map.of("createMetadata", "novalue")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not key=value");
        assertThat(DaprBinaryProvider.parseMetadata(" ")).isEmpty();
    }

    @Test
    void aFailedChunkWriteRemovesTheChunksAlreadyWrittenAndRecordsNothing() {
        Faulty faulty = new Faulty(backend);
        faulty.failCreateNumber = 3;
        DaprBinaryProvider provider = injected(faulty, Map.of("chunkSize", Integer.toString(CHUNK)));

        assertThatThrownBy(() -> provider.addStream(new TestBinaryStream(random(5 * CHUNK))))
                .isInstanceOf(BinaryStorageException.class)
                .hasMessageContaining("binding 'blobs'");

        assertThat(backend.bindingObjects("blobs")).isEmpty();
        assertThat(backend.stateKeys("statestore")).isEmpty();
    }

    @Test
    void aFailingSourceStreamRemovesTheChunksAlreadyWritten() {
        DaprBinaryProvider provider = injected(backend, Map.of("chunkSize", Integer.toString(CHUNK)));
        InputStream broken = new FilterInputStream(new java.io.ByteArrayInputStream(random(3 * CHUNK))) {
            private int reads;

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (++reads > 2) {
                    throw new IOException("client went away");
                }
                return super.read(b, off, Math.min(len, CHUNK));
            }
        };

        assertThatThrownBy(() -> provider.addStream(new TestBinaryStream(broken)))
                .isInstanceOf(IOException.class).hasMessage("client went away");
        assertThat(backend.bindingObjects("blobs")).isEmpty();
    }

    @Test
    void aStateStoreFailureWhileRecordingRemovesTheChunks() {
        Faulty faulty = new Faulty(backend);
        faulty.failInsert = true;
        DaprBinaryProvider provider = injected(faulty, Map.of("chunkSize", Integer.toString(CHUNK)));

        assertThatThrownBy(() -> provider.addStream(new TestBinaryStream(random(2 * CHUNK))))
                .isInstanceOf(BinaryStorageException.class)
                .hasMessageContaining("state store 'statestore'");
        assertThat(backend.bindingObjects("blobs")).isEmpty();
    }

    @Test
    void aStreamWithoutChecksumIsRefused() {
        DaprBinaryProvider provider = injected(backend, Map.of());
        TestBinaryStream noSha = new TestBinaryStream(random(3)) {
            @Override
            public String getSha1() {
                return null;
            }
        };

        assertThatThrownBy(() -> provider.addStream(noSha)).isInstanceOf(BinaryStorageException.class)
                .hasMessageContaining("no SHA-1");
        assertThat(backend.bindingObjects("blobs")).isEmpty();
    }

    @Test
    void aLostChunkSurfacesAsAnIOExceptionWhileReading() throws Exception {
        DaprBinaryProvider provider = injected(backend, Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(2 * CHUNK);
        String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();
        String second = backend.bindingObjects("blobs").stream().filter(n -> n.endsWith(".1")).findFirst()
                .orElseThrow();
        backend.invokeBinding("blobs", "delete", null, Map.of("fileName", second));

        try (InputStream in = provider.getStream(request(sha1))) {
            assertThat(in.read()).isEqualTo(content[0] & 0xff);
            assertThat(in.read(new byte[0], 0, 0)).isZero();
            assertThat(in.readNBytes(CHUNK - 1)).hasSize(CHUNK - 1);
            assertThatThrownBy(in::read).isInstanceOf(IOException.class).hasMessageContaining(second);
        }
    }

    @Test
    void singleByteReadsReachTheEndOfTheContent() throws Exception {
        DaprBinaryProvider provider = injected(backend, Map.of("chunkSize", "2"));
        String sha1 = provider.addStream(new TestBinaryStream(new byte[] {1, 2, 3})).getSha1();

        try (InputStream in = provider.getStream(request(sha1))) {
            assertThat(new int[] {in.read(), in.read(), in.read(), in.read()}).containsExactly(1, 2, 3, -1);
            assertThat(in.read(new byte[4], 0, 4)).isEqualTo(-1);
        }
    }

    @Test
    void aCorruptRecordOrAnUnreachableStateStoreIsABinaryStorageException() {
        DaprBinaryProvider provider = injected(backend, Map.of());
        backend.saveState("statestore", "blob-" + "a".repeat(40), "[1,2]");
        assertThatThrownBy(() -> provider.getStream(request("a".repeat(40))))
                .isInstanceOf(BinaryStorageException.class).hasMessageContaining("Corrupt");

        Faulty faulty = new Faulty(backend);
        faulty.failGet = true;
        DaprBinaryProvider down = injected(faulty, Map.of());
        assertThatThrownBy(() -> down.exists(request("b".repeat(40))))
                .isInstanceOf(BinaryStorageException.class).hasMessageContaining("Could not read the record");
    }

    @Test
    void aRecordChangedDuringDeleteIsLeftInPlace() throws Exception {
        Faulty faulty = new Faulty(backend);
        DaprBinaryProvider provider = injected(faulty, Map.of());
        String sha1 = provider.addStream(new TestBinaryStream(random(4))).getSha1();
        faulty.rewriteBeforeDelete = true;

        provider.delete(request(sha1));

        assertThat(backend.stateKeys("statestore")).containsExactly("blob-" + sha1);
        assertThat(backend.bindingObjects("blobs")).hasSize(1);
    }

    @Test
    void accessibilityFollowsTheSidecarAndStorageIsUnbounded() {
        DaprBinaryProvider provider = injected(backend, Map.of());
        assertThat(provider.isAccessible(Map.of())).isTrue();
        backend.setHealthy(false);
        assertThat(provider.isAccessible(Map.of())).isFalse();
        assertThat(provider.getStorageInfo()).isSameAs(BinaryProviderBase.INFINITE_STORAGE_INFO);
    }

    private DaprBinaryProvider provider(Map<String, String> params) {
        Map<String, String> all = new HashMap<>(params);
        all.putIfAbsent("daprHttpEndpoint", daprd.endpoint().toString());
        all.putIfAbsent("timeoutSeconds", "10");
        return BinaryProviderFactory.buildProvider(metaData(all), callback(), metrics(),
                new StorageTenantProperties("default", Map.of()));
    }

    /** The provider as the factory wires it, but with {@code client} instead of one built from the parameters. */
    private static DaprBinaryProvider injected(DaprClient client, Map<String, String> params) {
        DaprBinaryProvider provider = new DaprBinaryProvider(client);
        ProviderMetaData meta = metaData(params);
        org.jfrog.storage.binstore.providers.base.MutableBinaryProvider mutable =
                new org.jfrog.storage.binstore.providers.base.MutableBinaryProvider();
        mutable.setProviderMetaData(meta);
        mutable.setBinaryProviderCallback(callback());
        BinaryProviderBase empty = BinaryProviderFactory.buildProvider(new ProviderMetaData("empty", "empty"),
                callback(), metrics(), new StorageTenantProperties("default", Map.of()));
        mutable.setEmpty(empty);
        org.jfrog.storage.binstore.providers.base.MutableBinaryProviderInjector.setMutableBinaryProvider(provider,
                mutable);
        provider.setStorageTenantProperties(new StorageTenantProperties("default", Map.of()));
        provider.setStorageMetricRegistry(metrics());
        provider.initialize();
        return provider;
    }

    private static ProviderMetaData metaData(Map<String, String> params) {
        ProviderMetaData meta = new ProviderMetaData("dapr-test", "dapr");
        params.forEach((k, v) -> meta.addParam(new Param(k, v)));
        return meta;
    }

    private static BinaryProviderCallback callback() {
        BinaryProviderCallback callback = mock(BinaryProviderCallback.class);
        when(callback.getBinaryProvidersMap()).thenReturn(BinaryProviderClassScanner.loadProvidersMap());
        when(callback.createBinaryElement(any(), any(), any(), anyLong(), any())).thenAnswer(inv ->
                new BinaryElementImpl(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                        inv.<Long>getArgument(3)));
        return callback;
    }

    private static StorageMetricRegistryFactory metrics() {
        StorageMetricRegistryFactory factory = mock(StorageMetricRegistryFactory.class);
        when(factory.createRegistry(any(), any(), any())).thenReturn(mock(StorageMetricRegistry.class));
        return factory;
    }

    private static BinaryElementRequestImpl request(String sha1) {
        return new BinaryElementRequestImpl(sha1);
    }

    private static byte[] random(int size) {
        byte[] content = new byte[size];
        new Random(size).nextBytes(content);
        return content;
    }

    /** Delegates to a real client, failing or interfering where a test asks it to. */
    private static final class Faulty implements DaprClient {
        private final InMemoryDaprClient delegate;
        private final AtomicInteger creates = new AtomicInteger();
        int failCreateNumber = -1;
        boolean failInsert;
        boolean failGet;
        boolean rewriteBeforeDelete;

        Faulty(InMemoryDaprClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<StateEntry> getState(String store, String key) {
            if (failGet) {
                throw new DaprException("sidecar unreachable", null);
            }
            return delegate.getState(store, key);
        }

        @Override
        public void saveState(String store, String key, String valueJson) {
            delegate.saveState(store, key, valueJson);
        }

        @Override
        public void insertState(String store, String key, String valueJson) {
            if (failInsert) {
                throw new DaprException("state store down", 500, "ERR_STATE_SAVE");
            }
            delegate.insertState(store, key, valueJson);
        }

        @Override
        public void deleteState(String store, String key, String etag) {
            if (rewriteBeforeDelete) {
                StateEntry current = delegate.getState(store, key).orElseThrow();
                delegate.saveState(store, key, current.valueJson());
            }
            delegate.deleteState(store, key, etag);
        }

        @Override
        public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
            if (operation.equals("create") && creates.incrementAndGet() == failCreateNumber) {
                throw new DaprException("binding full", 500, "ERR_INVOKE_OUTPUT_BINDING");
            }
            return delegate.invokeBinding(binding, operation, data, metadata);
        }

        @Override
        public void publish(String pubsub, String topic, byte[] body, String contentType,
                            Map<String, String> metadata) {
            delegate.publish(pubsub, topic, body, contentType, metadata);
        }

        @Override
        public void saveState(String store, String key, String valueJson, String etag, Duration ttl) {
            delegate.saveState(store, key, valueJson, etag, ttl);
        }

        @Override
        public void scheduleJob(String name, DaprJob job, boolean overwrite) {
            delegate.scheduleJob(name, job, overwrite);
        }

        @Override
        public Optional<DaprJob> getJob(String name) {
            return delegate.getJob(name);
        }

        @Override
        public void deleteJob(String name) {
            delegate.deleteJob(name);
        }

        @Override
        public boolean isHealthy() {
            return delegate.isHealthy();
        }
    }
}
