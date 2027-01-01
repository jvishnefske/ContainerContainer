package org.artifactory.dapr.binstore;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.InMemoryDaprClient;
import org.jfrog.storage.binstore.common.BinaryElementImpl;
import org.jfrog.storage.binstore.common.BinaryElementRequestImpl;
import org.jfrog.storage.binstore.config.model.Param;
import org.jfrog.storage.binstore.config.model.ProviderMetaData;
import org.jfrog.storage.binstore.exceptions.BinaryNotFoundException;
import org.jfrog.storage.binstore.exceptions.BinaryStorageException;
import org.jfrog.storage.binstore.ifc.BinaryStoreContext;
import org.jfrog.storage.binstore.ifc.SkippableInputStream;
import org.jfrog.storage.binstore.ifc.model.BinaryElement;
import org.jfrog.storage.binstore.ifc.model.BinaryElementHeaders;
import org.jfrog.storage.binstore.ifc.model.BinaryElementState;
import org.jfrog.storage.binstore.ifc.model.StorageInfo;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistry;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistryFactory;
import org.jfrog.storage.binstore.providers.base.BinaryProviderBase;
import org.jfrog.storage.binstore.providers.base.BinaryProviderCallback;
import org.jfrog.storage.binstore.providers.builder.BinaryProviderFactory;
import org.jfrog.storage.binstore.providers.tools.BinaryProviderClassScanner;
import org.jfrog.storage.binstore.tenants.StorageTenantProperties;
import org.jfrog.storage.config.BinaryStoreConfigService;
import org.jfrog.storage.config.BinaryStoreConstValues;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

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
    private boolean rangeSupport;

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
        assertThat(backend.stateKeys("statestore")).contains("blob-" + sha1, "usage")
                .anyMatch(k -> k.startsWith("upload-")).hasSize(3);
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSecondUploadOfTheSameContentKeepsTheFirstAndDropsItsOwnChunks(boolean postgresql) throws Exception {
        backend.setInsertConflictAsError(postgresql);
        DaprBinaryProvider provider = provider(Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(2 * CHUNK);
        provider.addStream(new TestBinaryStream(content));
        String record = backend.getState("statestore", "blob-" + TestBinaryStream.sha1Of(content)).orElseThrow()
                .valueJson();

        BinaryElement again = provider.addStream(new TestBinaryStream(content));

        assertThat(again.getSha1()).isEqualTo(TestBinaryStream.sha1Of(content));
        assertThat(again.getLength()).isEqualTo(2 * CHUNK);
        assertThat(backend.getState("statestore", "blob-" + again.getSha1()).orElseThrow().valueJson())
                .isEqualTo(record);
        assertThat(backend.bindingObjects("blobs")).hasSize(2);
        assertThat(backend.stateKeys("statestore")).filteredOn(k -> k.startsWith("upload-")).hasSize(1);
        assertThat(provider.store().usage()).isEqualTo(new DaprBlobStore.Usage(2 * CHUNK, 1));
    }

    @Test
    void deleteRemovesTheRecordAndTheChunksThenAsksTheNextProvider() throws Exception {
        DaprBinaryProvider provider = provider(Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(CHUNK + 1);
        String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();

        assertThat(provider.delete(request(sha1))).isTrue();

        assertThat(backend.stateKeys("statestore")).containsExactly("usage");
        assertThat(backend.bindingObjects("blobs")).isEmpty();
        assertThat(provider.exists(request(sha1)).exists()).isFalse();
        assertThat(provider.delete(request(sha1))).isTrue();
        assertThat(provider.store().usage()).isEqualTo(new DaprBlobStore.Usage(0, 0));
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

            assertThat(s3.stateKeys("meta")).contains("cc/blob-" + sha1, "cc/usage").allMatch(k -> k.startsWith("cc/"));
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
        assertThatThrownBy(() -> provider(Map.of("maxSizeBytes", "-1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxSizeBytes must not be negative");
        assertThat(DaprBinaryProvider.parseMetadata(" ")).isEmpty();
    }

    @Test
    void aFailedChunkWriteRemovesTheChunksAlreadyWrittenAndRecordsNothing() {
        FaultyDaprClient faulty = new FaultyDaprClient(backend);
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
        assertThat(backend.stateKeys("statestore")).isEmpty();
    }

    @Test
    void aStateStoreFailureWhileRecordingRemovesTheChunks() {
        FaultyDaprClient faulty = new FaultyDaprClient(backend);
        faulty.failInsert = true;
        DaprBinaryProvider provider = injected(faulty, Map.of("chunkSize", Integer.toString(CHUNK)));

        assertThatThrownBy(() -> provider.addStream(new TestBinaryStream(random(2 * CHUNK))))
                .isInstanceOf(BinaryStorageException.class)
                .hasMessageContaining("state store 'statestore'");
        assertThat(backend.bindingObjects("blobs")).isEmpty();
        assertThat(backend.stateKeys("statestore")).isEmpty();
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

        FaultyDaprClient faulty = new FaultyDaprClient(backend);
        faulty.failGet = true;
        DaprBinaryProvider down = injected(faulty, Map.of());
        assertThatThrownBy(() -> down.exists(request("b".repeat(40))))
                .isInstanceOf(BinaryStorageException.class).hasMessageContaining("Could not read the record");
        assertThatThrownBy(() -> down.delete(request("b".repeat(40))))
                .isInstanceOf(BinaryStorageException.class).hasMessageContaining("Could not read the record");
    }

    @Test
    void aRecordChangedDuringDeleteIsLeftInPlace() throws Exception {
        FaultyDaprClient faulty = new FaultyDaprClient(backend);
        DaprBinaryProvider provider = injected(faulty, Map.of());
        String sha1 = provider.addStream(new TestBinaryStream(random(4))).getSha1();
        faulty.rewriteBeforeDelete = true;

        provider.delete(request(sha1));

        assertThat(backend.stateKeys("statestore")).contains("blob-" + sha1);
        assertThat(backend.bindingObjects("blobs")).hasSize(1);
    }

    @Test
    void accessibilityFollowsTheSidecar() {
        DaprBinaryProvider provider = injected(backend, Map.of());
        assertThat(provider.isAccessible(Map.of())).isTrue();
        backend.setHealthy(false);
        assertThat(provider.isAccessible(Map.of())).isFalse();
    }

    @Test
    void storageInfoReportsTheBytesStoredAgainstMaxSize() throws Exception {
        DaprBinaryProvider unbounded = injected(backend, Map.of());
        unbounded.addStream(new TestBinaryStream(random(300)));
        StorageInfo info = unbounded.getStorageInfo();
        assertThat(info.getUsedSpace()).isEqualTo(300);
        assertThat(info.getTotalSpace()).isEqualTo(Long.MAX_VALUE);
        assertThat(info.getFreeSpace()).isEqualTo(Long.MAX_VALUE);
        assertThat(info.getFreeSpaceInPercent()).isEqualTo(100);

        DaprBinaryProvider bounded = injected(backend, Map.of("maxSizeBytes", "1000"));
        bounded.addStream(new TestBinaryStream(random(450)));
        info = bounded.getStorageInfo();
        assertThat(info.getUsedSpace()).isEqualTo(750);
        assertThat(info.getTotalSpace()).isEqualTo(1000);
        assertThat(info.getFreeSpace()).isEqualTo(250);
        assertThat(info.getUsageSpaceInPercent()).isEqualTo(75);
        assertThat(info.getFreeSpaceInPercent()).isEqualTo(25);

        StorageInfo full = DaprBinaryProvider.storageInfo(1500, 1000);
        assertThat(full.getFreeSpace()).isZero();
        assertThat(full.getUsageSpaceInPercent()).isEqualTo(100);
        assertThat(DaprBinaryProvider.storageInfo(-5, 0).getUsedSpace()).isZero();
    }

    @Test
    void storageInfoIsUnboundedWithoutTrackingAndUnknownWhenTheSidecarFails() throws Exception {
        DaprBinaryProvider untracked = injected(backend, Map.of("trackUsage", "false"));
        untracked.addStream(new TestBinaryStream(random(10)));
        assertThat(untracked.getStorageInfo()).isSameAs(BinaryProviderBase.INFINITE_STORAGE_INFO);
        assertThat(backend.stateKeys("statestore")).doesNotContain("usage");

        FaultyDaprClient faulty = new FaultyDaprClient(backend);
        faulty.failGet = true;
        assertThat(injected(faulty, Map.of()).getStorageInfo()).isSameAs(BinaryProviderBase.UNKNOWN_STORAGE_INFO);
    }

    @ParameterizedTest
    @CsvSource({
            "bytes=0-9, 0, 10",
            "bytes=65530-65545, 65530, 16",
            "bytes=131072-, 131072, 65541",
            "bytes=-5, 196608, 5",
            "bytes=196600-999999, 196600, 13",
    })
    void aSingleRangeRequestGetsARangedStreamFromTheChunkThatHoldsIt(String range, long offset, int count)
            throws Exception {
        rangeSupport = true;
        FaultyDaprClient counting = new FaultyDaprClient(backend);
        DaprBinaryProvider provider = injected(counting, Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(3 * CHUNK + 5);
        String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();

        try (InputStream in = provider.getStream(new BinaryElementRequestImpl(sha1, Map.of("Range", range)))) {
            assertThat(in).isInstanceOf(SkippableInputStream.class);
            assertThat(((SkippableInputStream) in).isRangedStream()).isTrue();
            // Artifactory (SingleRangeSkipInputStream) only trusts a ranged stream whose available() is positive
            assertThat(in.available()).isPositive();
            assertThat(in.readAllBytes()).isEqualTo(Arrays.copyOfRange(content, (int) offset, (int) offset + count));
        }
    }

    @Test
    void rangesAreIgnoredWhenDisabledMultipleOrUnsatisfiable() throws Exception {
        DaprBinaryProvider provider = injected(backend, Map.of("chunkSize", Integer.toString(CHUNK)));
        byte[] content = random(CHUNK + 3);
        String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();

        assertRangeIgnored(provider, sha1, Map.of("Range", "bytes=0-1"), content);
        rangeSupport = true;
        provider = injected(backend, Map.of("chunkSize", Integer.toString(CHUNK)));
        assertRangeIgnored(provider, sha1, Map.of("Range", "bytes=0-1,5-6"), content);
        assertRangeIgnored(provider, sha1, Map.of("Range", "bytes=0-1", "If-Range", "x"), content);
        assertRangeIgnored(provider, sha1, Map.of("Range", "bytes=0-1",
                BinaryElementHeaders.STORAGE_DISABLE_RANGE_SUPPORT.getHeaderName(), "true"), content);
        assertRangeIgnored(provider, sha1, Map.of("Range", "bytes=999999-"), content);
        assertRangeIgnored(provider, sha1, Map.of(), content);
    }

    @Test
    void parseRangeAcceptsOnlyOneSatisfiableByteRange() {
        assertThat(DaprBinaryProvider.parseRange("bytes=2-4", 10)).containsExactly(2, 3);
        assertThat(DaprBinaryProvider.parseRange(" bytes = 2 - ", 10)).containsExactly(2, 8);
        assertThat(DaprBinaryProvider.parseRange("bytes=-20", 10)).containsExactly(0, 10);
        assertThat(DaprBinaryProvider.parseRange("bytes=-0", 10)).isNull();
        assertThat(DaprBinaryProvider.parseRange("bytes=-3", 0)).isNull();
        assertThat(DaprBinaryProvider.parseRange("bytes=-", 10)).isNull();
        assertThat(DaprBinaryProvider.parseRange("bytes=5-2", 10)).isNull();
        assertThat(DaprBinaryProvider.parseRange("bytes=10-", 10)).isNull();
        assertThat(DaprBinaryProvider.parseRange("items=1-2", 10)).isNull();
        assertThat(DaprBinaryProvider.parseRange(null, 10)).isNull();
        assertThat(DaprBinaryProvider.parseRange("bytes=99999999999999999999-", 10)).isNull();
    }

    @Test
    void skipMovesOverWholeChunksWithoutFetchingThem() throws Exception {
        InMemoryDaprClient counted = new InMemoryDaprClient();
        try (FakeDaprdServer server = new FakeDaprdServer(counted)) {
            DaprBinaryProvider provider = provider(Map.of("chunkSize", Integer.toString(CHUNK),
                    "daprHttpEndpoint", server.endpoint().toString()));
            byte[] content = random(4 * CHUNK);
            String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();
            int before = server.requests().size();

            try (InputStream in = provider.getStream(request(sha1))) {
                assertThat(in.skip(3L * CHUNK + 7)).isEqualTo(3L * CHUNK + 7);
                assertThat(in.available()).isEqualTo(CHUNK - 7);
                assertThat(in.read()).isEqualTo(content[3 * CHUNK + 7] & 0xff);
                assertThat(in.available()).isEqualTo(CHUNK - 8);
                assertThat(in.skip(-1)).isZero();
                assertThat(in.skip(10L * CHUNK)).isEqualTo(CHUNK - 8);
                assertThat(in.available()).isZero();
                assertThat(in.read()).isEqualTo(-1);
            }
            long gets = server.requests().subList(before, server.requests().size()).stream()
                    .filter(r -> r.bodyAsString().contains("\"operation\":\"get\"")).count();
            assertThat(gets).isEqualTo(1);
        }
    }

    private void assertRangeIgnored(DaprBinaryProvider provider, String sha1, Map<String, String> headers,
                                    byte[] content) throws IOException {
        try (InputStream in = provider.getStream(new BinaryElementRequestImpl(sha1, headers))) {
            assertThat(in).isNotInstanceOf(SkippableInputStream.class);
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
    }

    private DaprBinaryProvider provider(Map<String, String> params) {
        Map<String, String> all = new HashMap<>(params);
        all.putIfAbsent("daprHttpEndpoint", daprd.endpoint().toString());
        all.putIfAbsent("timeoutSeconds", "10");
        return BinaryProviderFactory.buildProvider(metaData(all), callback(), metrics(),
                new StorageTenantProperties("default", Map.of()));
    }

    /** The provider as the factory wires it, but with {@code client} instead of one built from the parameters. */
    private DaprBinaryProvider injected(DaprClient client, Map<String, String> params) {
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

    private BinaryProviderCallback callback() {
        BinaryProviderCallback callback = mock(BinaryProviderCallback.class);
        when(callback.getBinaryProvidersMap()).thenReturn(BinaryProviderClassScanner.loadProvidersMap());
        when(callback.createBinaryElement(any(), any(), any(), anyLong(), any())).thenAnswer(inv ->
                new BinaryElementImpl(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                        inv.<Long>getArgument(3)));
        BinaryStoreContext context = mock(BinaryStoreContext.class);
        BinaryStoreConfigService config = mock(BinaryStoreConfigService.class);
        when(callback.getBinaryStoreContext()).thenReturn(context);
        when(context.getBinaryStoreConfigService()).thenReturn(config);
        when(config.getBoolValue(BinaryStoreConstValues.cloudBinaryStoreRangeSupportEnabled)).thenReturn(rangeSupport);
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

    static byte[] random(int size) {
        byte[] content = new byte[size];
        new Random(size).nextBytes(content);
        return content;
    }
}
