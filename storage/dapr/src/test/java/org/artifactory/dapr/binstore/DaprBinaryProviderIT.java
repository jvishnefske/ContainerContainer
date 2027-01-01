package org.artifactory.dapr.binstore;

import org.artifactory.dapr.Daprd;
import org.jfrog.storage.binstore.common.BinaryElementRequestImpl;
import org.jfrog.storage.binstore.config.model.Param;
import org.jfrog.storage.binstore.config.model.ProviderMetaData;
import org.jfrog.storage.binstore.exceptions.BinaryNotFoundException;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistry;
import org.jfrog.storage.binstore.metrics.StorageMetricRegistryFactory;
import org.jfrog.storage.binstore.providers.base.BinaryProviderCallback;
import org.jfrog.storage.binstore.providers.builder.BinaryProviderFactory;
import org.jfrog.storage.binstore.providers.tools.BinaryProviderClassScanner;
import org.jfrog.storage.binstore.tenants.StorageTenantProperties;
import org.jfrog.storage.binstore.common.BinaryElementImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** D2 against a real daprd: the dapr binary provider stores, dedupes, streams and deletes through components/local. */
class DaprBinaryProviderIT {

    private static Daprd daprd;
    private static DaprBinaryProvider provider;

    @BeforeAll
    static void start() throws Exception {
        daprd = Daprd.start(0);
        ProviderMetaData meta = new ProviderMetaData("dapr", "dapr");
        meta.addParam(new Param("daprHttpEndpoint", daprd.endpoint().toString()));
        BinaryProviderCallback callback = mock(BinaryProviderCallback.class);
        when(callback.getBinaryProvidersMap()).thenReturn(BinaryProviderClassScanner.loadProvidersMap());
        when(callback.createBinaryElement(any(), any(), any(), anyLong(), any())).thenAnswer(inv ->
                new BinaryElementImpl(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                        inv.<Long>getArgument(3)));
        StorageMetricRegistryFactory metrics = mock(StorageMetricRegistryFactory.class);
        when(metrics.createRegistry(any(), any(), any())).thenReturn(mock(StorageMetricRegistry.class));
        provider = BinaryProviderFactory.buildProvider(meta, callback, metrics,
                new StorageTenantProperties("default", Map.of()));
    }

    @AfterAll
    static void stop() throws Exception {
        if (daprd != null) {
            daprd.close();
        }
    }

    @Test
    void aTenMebibyteBinaryRoundTripsInChunksDedupesAndDeletes() throws Exception {
        byte[] content = new byte[10 * 1024 * 1024 + 3];
        new Random(10).nextBytes(content);
        String sha1 = TestBinaryStream.sha1Of(content);

        assertThat(provider.addStream(new TestBinaryStream(content)).getSha1()).isEqualTo(sha1);
        assertThat(blobFiles()).isEqualTo(11);
        assertThat(provider.exists(new BinaryElementRequestImpl(sha1)).exists()).isTrue();
        try (InputStream in = provider.getStream(new BinaryElementRequestImpl(sha1))) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }

        provider.addStream(new TestBinaryStream(content));
        assertThat(blobFiles()).as("duplicate upload leaves no extra chunks").isEqualTo(11);

        provider.delete(new BinaryElementRequestImpl(sha1));
        assertThat(blobFiles()).isZero();
        assertThat(provider.exists(new BinaryElementRequestImpl(sha1)).exists()).isFalse();
        assertThatThrownBy(() -> provider.getStream(new BinaryElementRequestImpl(sha1)))
                .isInstanceOf(BinaryNotFoundException.class);
    }

    @Test
    void anEmptyBinaryIsStoredWithoutChunks() throws Exception {
        String sha1 = provider.addStream(new TestBinaryStream(new byte[0])).getSha1();
        try (InputStream in = provider.getStream(new BinaryElementRequestImpl(sha1))) {
            assertThat(in.readAllBytes()).isEmpty();
        }
        provider.delete(new BinaryElementRequestImpl(sha1));
        assertThat(provider.isAccessible(Map.of())).isTrue();
    }

    @Test
    void rangedReadsUsageAndTheSweepWorkOnLocalstorage() throws Exception {
        byte[] content = new byte[3 * 1024 * 1024 + 11];
        new Random(3).nextBytes(content);
        long usedBefore = provider.getStorageInfo().getUsedSpace();
        String sha1 = provider.addStream(new TestBinaryStream(content)).getSha1();
        assertThat(provider.getStorageInfo().getUsedSpace()).isEqualTo(usedBefore + content.length);
        try (InputStream in = provider.store().open(provider.store().manifest(sha1).orElseThrow(), 2 * 1024 * 1024
                - 3, 7)) {
            assertThat(in.readAllBytes()).isEqualTo(java.util.Arrays.copyOfRange(content, 2 * 1024 * 1024 - 3,
                    2 * 1024 * 1024 + 4));
        }

        // an orphan: chunks and an upload record from long ago, no binary record
        String crashed = "0badc0de-0000-4000-8000-000000000002";
        org.artifactory.dapr.HttpDaprClient client = new org.artifactory.dapr.HttpDaprClient(daprd.endpoint(), null,
                java.time.Duration.ofSeconds(10));
        client.saveState("statestore", "upload-" + crashed, "{\"v\":1,\"started\":0}");
        client.invokeBinding("blobs", "create", new byte[] {9}, Map.of("fileName", crashed + ".0"));
        long files = blobFiles();

        DaprBlobStore.SweepReport report = provider.store().sweep(java.time.Duration.ofHours(1), false);

        assertThat(report.orphaned()).isEqualTo(1);
        assertThat(report.chunksDeleted()).isEqualTo(1);
        assertThat(report.live()).isGreaterThanOrEqualTo(1);
        assertThat(blobFiles()).isEqualTo(files - 1);
        try (InputStream in = provider.getStream(new BinaryElementRequestImpl(sha1))) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        provider.delete(new BinaryElementRequestImpl(sha1));
        assertThat(provider.getStorageInfo().getUsedSpace()).isEqualTo(usedBefore);
    }

    private static long blobFiles() throws Exception {
        try (Stream<java.nio.file.Path> files = Files.list(daprd.blobsDir())) {
            return files.count();
        }
    }
}
