package org.artifactory.dapr.binstore;

import org.artifactory.dapr.Daprd;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.ParityServices;
import org.jfrog.storage.binstore.common.BinaryElementImpl;
import org.jfrog.storage.binstore.common.BinaryElementRequestImpl;
import org.jfrog.storage.binstore.config.model.Param;
import org.jfrog.storage.binstore.config.model.ProviderMetaData;
import org.jfrog.storage.binstore.exceptions.BinaryNotFoundException;
import org.jfrog.storage.binstore.ifc.BinaryStoreContext;
import org.jfrog.storage.binstore.ifc.model.BinaryElement;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistry;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistryFactory;
import org.jfrog.storage.binstore.providers.base.BinaryProviderBase;
import org.jfrog.storage.binstore.providers.base.BinaryProviderCallback;
import org.jfrog.storage.binstore.providers.builder.BinaryProviderFactory;
import org.jfrog.storage.binstore.providers.tools.BinaryProviderClassScanner;
import org.jfrog.storage.binstore.tenants.StorageTenantProperties;
import org.jfrog.storage.config.BinaryStoreConfigService;
import org.jfrog.storage.config.BinaryStoreConstValues;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S1 parity run: the dapr binary provider on a real S3 API (MinIO) and a real PostgreSQL state store, through
 * daprd 1.19.3 with {@code components/parity}, against the stock {@code file-system} provider on local disk. The
 * same binaries go into both; every observable answer (checksums, lengths, existence, content, ranged reads,
 * duplicate uploads, deletes) must match. Then the filestore the stock provider wrote is copied into Dapr with
 * {@link DaprBinstoreTool} and verified byte for byte, and the orphan sweep runs against the real object listing.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DaprParityIT {

    private static final int MIB = 1024 * 1024;
    private static final int[] SIZES = {0, 1, 1000, MIB - 1, MIB, MIB + 1, 5 * MIB + 17};

    private static ParityServices services;
    private static Daprd daprd;
    private static Path filestore;
    private static BinaryProviderBase fileSystem;
    private static DaprBinaryProvider dapr;
    private static final Map<String, byte[]> STORED = new LinkedHashMap<>();

    @BeforeAll
    static void start() throws Exception {
        services = ParityServices.start();
        daprd = Daprd.start("parity", services.replacements(), 0, null);
        filestore = Files.createTempDirectory("parity-filestore");
        // the factory applies no defaults (binarystore.xml parsing does): give the stock provider its two paths
        fileSystem = build("file-system", Map.of("binariesDir", filestore.toString(), "tempDir", "_pre"));
        dapr = (DaprBinaryProvider) build("dapr", Map.of("daprHttpEndpoint", daprd.endpoint().toString(),
                "keyMetadata", "key", "createMetadata", "decodeBase64=true", "keyPrefix", "parity/"));
    }

    @AfterAll
    static void stop() throws Exception {
        if (daprd != null) {
            daprd.close();
        }
        if (services != null) {
            services.close();
        }
    }

    @Test
    @Order(1)
    void bothProvidersAnswerTheSameForEveryBinary() throws Exception {
        for (int size : SIZES) {
            byte[] content = new byte[size];
            new Random(size).nextBytes(content);
            BinaryElement fs = fileSystem.addStream(new TestBinaryStream(content));
            BinaryElement dp = dapr.addStream(new TestBinaryStream(content));
            assertThat(List.of(dp.getSha1(), dp.getSha2(), dp.getMd5(), dp.getLength()))
                    .as("element of %d bytes", size)
                    .isEqualTo(List.of(fs.getSha1(), fs.getSha2(), fs.getMd5(), fs.getLength()));
            STORED.put(fs.getSha1(), content);
        }
        for (Map.Entry<String, byte[]> e : STORED.entrySet()) {
            String sha1 = e.getKey();
            assertThat(dapr.exists(new BinaryElementRequestImpl(sha1)).exists())
                    .isEqualTo(fileSystem.exists(new BinaryElementRequestImpl(sha1)).exists()).isTrue();
            assertThat(read(dapr, sha1, Map.of())).isEqualTo(read(fileSystem, sha1, Map.of())).isEqualTo(e.getValue());
        }
        assertThat(dapr.getStorageInfo().getUsedSpace()).isEqualTo(Arrays.stream(SIZES).asLongStream().sum());
    }

    @Test
    @Order(2)
    void rangedReadsMatchTheSameBytesOfTheFullContent() throws Exception {
        byte[] big = STORED.values().stream().filter(c -> c.length == 5 * MIB + 17).findFirst().orElseThrow();
        String sha1 = TestBinaryStream.sha1Of(big);
        for (String range : List.of("bytes=0-0", "bytes=1048575-1048577", "bytes=3000000-", "bytes=-17",
                "bytes=5242879-9999999")) {
            long[] r = DaprBinaryProvider.parseRange(range, big.length);
            assertThat(read(dapr, sha1, Map.of("Range", range))).as(range)
                    .isEqualTo(Arrays.copyOfRange(big, (int) r[0], (int) (r[0] + r[1])));
        }
    }

    @Test
    @Order(3)
    void duplicatesAndDeletesBehaveTheSame() throws Exception {
        byte[] content = STORED.values().stream().filter(c -> c.length == MIB + 1).findFirst().orElseThrow();
        String sha1 = TestBinaryStream.sha1Of(content);
        long objects = objectCount();
        // PostgreSQL answers a duplicate insert-only write with HTTP 500, not 409: still a duplicate
        assertThat(dapr.addStream(new TestBinaryStream(content)).getSha1())
                .isEqualTo(fileSystem.addStream(new TestBinaryStream(content)).getSha1());
        assertThat(objectCount()).as("the duplicate left no chunks behind").isEqualTo(objects);

        fileSystem.delete(new BinaryElementRequestImpl(sha1));
        dapr.delete(new BinaryElementRequestImpl(sha1));
        assertThat(dapr.exists(new BinaryElementRequestImpl(sha1)).exists())
                .isEqualTo(fileSystem.exists(new BinaryElementRequestImpl(sha1)).exists()).isFalse();
        assertThatThrownBy(() -> dapr.getStream(new BinaryElementRequestImpl(sha1)))
                .isInstanceOf(BinaryNotFoundException.class);
        assertThatThrownBy(() -> fileSystem.getStream(new BinaryElementRequestImpl(sha1)))
                .isInstanceOf(BinaryNotFoundException.class);
        assertThat(objectCount()).isEqualTo(objects - 2);
        STORED.remove(sha1);
    }

    @Test
    @Order(4)
    void theCopyToolMovesTheStockFilestoreIntoDaprAndVerifiesIt() throws Exception {
        String[] target = {"--key-metadata", "key", "--create-metadata", "decodeBase64=true", "--key-prefix",
                "copied/", "--filestore", filestore.resolve("default").toString()}; // <binariesDir>/<tenant>/<xx>/
        assertThat(tool("copy", target)).endsWith("copy: 6 files, 6 copied (" + (Arrays.stream(SIZES).sum()
                - (MIB + 1)) + " bytes), 0 already present, 0 problems");
        assertThat(tool("copy", target)).endsWith("6 already present, 0 problems");
        assertThat(tool("verify", append(target, "--content"))).endsWith("verify: 6 files, 6 ok (content checked),"
                + " 0 problems");
    }

    @Test
    @Order(5)
    void theSweepRemovesOrphansFromTheRealObjectListing() throws Exception {
        DaprBlobStore store = dapr.store();
        store.setListPage(3);
        HttpDaprClient client = new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(30));
        String crashed = "0badc0de-0000-4000-8000-000000000001";
        client.saveState("statestore", "parity/upload-" + crashed, "{\"v\":1,\"started\":0}");
        for (int i = 0; i < 2; i++) {
            client.invokeBinding("blobs", "create", new byte[] {1, 2, 3},
                    Map.of("key", "parity/" + crashed + "." + i, "decodeBase64", "true"));
        }
        long before = objectCount();

        DaprBlobStore.SweepReport report = store.sweep(Duration.ofHours(1), false);

        assertThat(report.orphaned()).isEqualTo(1);
        assertThat(report.chunksDeleted()).isEqualTo(2);
        assertThat(report.live()).isEqualTo(STORED.size() - 1); // the empty binary has no chunks
        assertThat(report.failures()).isZero();
        assertThat(objectCount()).isEqualTo(before - 2);
        assertThat(client.getState("statestore", "parity/upload-" + crashed)).isEmpty();
        for (Map.Entry<String, byte[]> e : STORED.entrySet()) {
            assertThat(read(dapr, e.getKey(), Map.of())).isEqualTo(e.getValue());
        }
    }

    private static long objectCount() throws Exception {
        try (var walk = Files.walk(services.bucketDir())) {
            return walk.filter(p -> p.getFileName().toString().equals("xl.meta")).count();
        }
    }

    private static String tool(String command, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String[] all = new String[args.length + 3];
        all[0] = command;
        all[1] = "--dapr-endpoint";
        all[2] = daprd.endpoint().toString();
        System.arraycopy(args, 0, all, 3, args.length);
        new DaprBinstoreTool(new PrintStream(out, true, StandardCharsets.UTF_8),
                o -> new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(30))).run(all);
        return out.toString(StandardCharsets.UTF_8).strip();
    }

    private static String[] append(String[] args, String extra) {
        String[] all = Arrays.copyOf(args, args.length + 1);
        all[args.length] = extra;
        return all;
    }

    private static byte[] read(BinaryProviderBase provider, String sha1, Map<String, String> headers)
            throws Exception {
        try (InputStream in = provider.getStream(new BinaryElementRequestImpl(sha1, headers))) {
            return in.readAllBytes();
        }
    }

    private static BinaryProviderBase build(String type, Map<String, String> params) {
        ProviderMetaData meta = new ProviderMetaData(type, type);
        params.forEach((k, v) -> meta.addParam(new Param(k, v)));
        BinaryProviderCallback callback = mock(BinaryProviderCallback.class);
        when(callback.getBinaryProvidersMap()).thenReturn(BinaryProviderClassScanner.loadProvidersMap());
        when(callback.createBinaryElement(any(), any(), any(), anyLong(), any())).thenAnswer(inv ->
                new BinaryElementImpl(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                        inv.<Long>getArgument(3)));
        when(callback.getCurrentSpanTraceIdSupplier()).thenReturn(() -> "parity-it");
        when(callback.getTraceIdSupplier()).thenReturn(() -> "parity-it");
        BinaryStoreContext context = mock(BinaryStoreContext.class);
        BinaryStoreConfigService config = mock(BinaryStoreConfigService.class);
        when(callback.getBinaryStoreContext()).thenReturn(context);
        when(context.getBinaryStoreConfigService()).thenReturn(config);
        when(config.getBoolValue(BinaryStoreConstValues.cloudBinaryStoreRangeSupportEnabled)).thenReturn(true);
        StorageMetricRegistryFactory metrics = mock(StorageMetricRegistryFactory.class);
        when(metrics.createRegistry(any(), any(), any())).thenReturn(mock(StorageMetricRegistry.class));
        return BinaryProviderFactory.buildProvider(meta, callback, metrics,
                new StorageTenantProperties("default", Map.of()));
    }
}
