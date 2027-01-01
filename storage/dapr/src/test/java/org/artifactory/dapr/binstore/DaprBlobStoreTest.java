package org.artifactory.dapr.binstore;

import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.artifactory.dapr.binstore.DaprBinaryProviderTest.random;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The storage logic behind the dapr binary provider: uploads, ranged reads, usage and the orphan sweep. */
class DaprBlobStoreTest {

    private static final int CHUNK = 16;
    private static final Duration GRACE = Duration.ofHours(1);

    private final MutableClock clock = new MutableClock();

    @Test
    void openReadsOnlyTheRequestedBytes() throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprBlobStore store = store(dapr, "");
        byte[] content = random(5 * CHUNK + 3);
        BlobManifest manifest = put(store, content);

        for (long[] r : new long[][] {{0, 0}, {0, 1}, {15, 2}, {16, 16}, {17, 1000}, {83, 5}, {1000, 5}}) {
            try (InputStream in = store.open(manifest, r[0], r[1])) {
                int from = (int) Math.min(r[0], content.length);
                int to = (int) Math.min(content.length, from + r[1]);
                assertThat(in.readAllBytes()).as("range %d+%d", r[0], r[1])
                        .isEqualTo(java.util.Arrays.copyOfRange(content, from, to));
            }
        }
        assertThatThrownBy(() -> store.open(manifest, -1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.open(manifest, 0, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aChunkShorterThanItsManifestIsAnIOException() throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprBlobStore store = store(dapr, "");
        BlobManifest manifest = put(store, random(2 * CHUNK));
        dapr.invokeBinding("blobs", "create", new byte[3], Map.of("fileName", manifest.upload() + ".1"));

        try (InputStream in = store.open(manifest, CHUNK + 5, 4)) {
            assertThatThrownBy(in::read).isInstanceOf(IOException.class).hasMessageContaining("holds 3 bytes");
        }
    }

    @Test
    void aTimeoutAfterTheRecordWasWrittenKeepsTheUpload() throws Exception {
        FaultyDaprClient faulty = new FaultyDaprClient(new InMemoryDaprClient());
        faulty.insertSucceedsThenFails = true;
        DaprBlobStore store = store(faulty, "");
        byte[] content = random(40);

        BlobManifest manifest = put(store, content);

        assertThat(store.manifest(manifest.sha1())).contains(manifest);
        try (InputStream in = store.open(manifest, 0, 40)) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        assertThat(store.usage()).isEqualTo(new DaprBlobStore.Usage(40, 1));
    }

    @Test
    void anUploadThatCannotBeRecordedFailsBeforeWritingChunks() {
        FaultyDaprClient faulty = new FaultyDaprClient(new InMemoryDaprClient());
        faulty.failSave = true;
        DaprBlobStore store = store(faulty, "");

        assertThatThrownBy(() -> put(store, random(40))).isInstanceOf(DaprBlobStoreException.class)
                .hasMessageContaining("Could not record an upload");
        assertThat(faulty.delegate.bindingObjects("blobs")).isEmpty();
    }

    @Test
    void aFailureSavingTheUploadsChecksumRemovesItsChunks() {
        FaultyDaprClient faulty = new FaultyDaprClient(new InMemoryDaprClient());
        DaprBlobStore store = store(faulty, "");
        DaprBlobStore.ChecksumSource failingLater = () -> {
            faulty.failSavePrefix = "upload-";
            return new DaprBlobStore.Checksums("a".repeat(40), null, null);
        };

        assertThatThrownBy(() -> store.put(new ByteArrayInputStream(random(40)), failingLater))
                .isInstanceOf(DaprBlobStoreException.class).hasMessageContaining("Could not record binary");
        assertThat(faulty.delegate.bindingObjects("blobs")).isEmpty();
    }

    @Test
    void aFailingChecksumSourceRemovesTheChunks() {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprBlobStore store = store(dapr, "");

        assertThatThrownBy(() -> store.put(new ByteArrayInputStream(random(40)), () -> {
            throw new IOException("digest lost");
        })).isInstanceOf(IOException.class).hasMessage("digest lost");
        assertThat(dapr.bindingObjects("blobs")).isEmpty();
        assertThat(dapr.stateKeys("statestore")).isEmpty();
    }

    @Test
    void concurrentUploadsNeverLoseAUsageUpdate() throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprBlobStore store = store(dapr, "");
        List<Future<BlobManifest>> uploads = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 40; i++) {
                byte[] content = random(100 + i);
                uploads.add(pool.submit(() -> put(store, content)));
            }
        }
        long bytes = 0;
        for (Future<BlobManifest> f : uploads) {
            bytes += f.get().length();
        }
        assertThat(store.usage()).isEqualTo(new DaprBlobStore.Usage(bytes, 40));
    }

    @Test
    void usageRetriesOnContentionAndGivesUpQuietly() throws Exception {
        FaultyDaprClient faulty = new FaultyDaprClient(new InMemoryDaprClient());
        DaprBlobStore store = store(faulty, "");
        put(store, random(10));
        faulty.usageConflicts = 3;
        put(store, random(11));
        assertThat(store.usage()).isEqualTo(new DaprBlobStore.Usage(21, 2));

        faulty.usageConflicts = 1000;
        put(store, random(12));
        assertThat(store.usage()).as("a lost update only skews the statistics").isEqualTo(
                new DaprBlobStore.Usage(21, 2));

        faulty.failGetPrefix = "usage";
        assertThatThrownBy(store::usage).isInstanceOf(DaprBlobStoreException.class)
                .hasMessageContaining("usage record");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fileName", "key"})
    void sweepRemovesOnlyOrphansOlderThanTheGracePeriod(String keyMetadata) throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient(keyMetadata);
        try (FakeDaprdServer server = new FakeDaprdServer(dapr)) {
            DaprBlobStore store = new DaprBlobStore(new HttpDaprClient(server.endpoint(), null,
                    Duration.ofSeconds(10)), settings(keyMetadata, "cc/"), clock);
            BlobManifest live = put(store, random(3 * CHUNK));
            BlobManifest deleted = put(store, random(2 * CHUNK + 1));
            // a process that died mid-upload: an upload record and chunks, no checksum, no blob record
            String crashed = "11111111-2222-3333-4444-555555555555";
            dapr.saveState("statestore", "cc/upload-" + crashed, "{\"v\":1,\"started\":" + clock.millis() + "}");
            chunk(dapr, keyMetadata, "cc/" + crashed + ".0");
            chunk(dapr, keyMetadata, "cc/" + crashed + ".1");
            // a delete whose chunk removal failed: the upload record has the checksum, the blob record is gone
            dapr.deleteState("statestore", "cc/blob-" + deleted.sha1(), null);
            // chunks nobody recorded (another prefix, phase 1): never touched
            chunk(dapr, keyMetadata, "cc/99999999-8888-7777-6666-555555555555.0");
            chunk(dapr, keyMetadata, "other/11111111-2222-3333-4444-555555555555.0");
            chunk(dapr, keyMetadata, "cc/not-a-chunk");

            assertThat(store.sweep(GRACE, false)).isEqualTo(new DaprBlobStore.SweepReport(4, 1, 2, 1, 0, 0, 0));

            clock.advance(GRACE.plusSeconds(1));
            BlobManifest young = put(store, random(CHUNK));
            dapr.deleteState("statestore", "cc/blob-" + young.sha1(), null);
            assertThat(store.sweep(GRACE, true)).isEqualTo(new DaprBlobStore.SweepReport(5, 1, 1, 1, 2, 0, 0));
            assertThat(dapr.bindingObjects("blobs")).hasSize(3 + 3 + 2 + 1 + 3);

            assertThat(store.sweep(GRACE, false)).isEqualTo(new DaprBlobStore.SweepReport(5, 1, 1, 1, 2, 5, 0));
            assertThat(dapr.bindingObjects("blobs")).hasSize(3 + 1 + 3)
                    .noneMatch(n -> n.startsWith("cc/" + deleted.upload()) || n.startsWith("cc/" + crashed));
            assertThat(dapr.stateKeys("statestore")).doesNotContain("cc/upload-" + crashed,
                    "cc/upload-" + deleted.upload());
            try (InputStream in = store.open(live, 0, live.length())) {
                assertThat(in.readAllBytes()).hasSize(3 * CHUNK);
            }
        }
    }

    @Test
    void sweepPagesThroughAnObjectStoreListing() throws Exception {
        InMemoryDaprClient dapr = new InMemoryDaprClient("key");
        DaprBlobStore store = new DaprBlobStore(dapr, settings("key", ""), clock);
        List<BlobManifest> stored = new ArrayList<>();
        for (int i = 0; i < 1100; i++) {
            stored.add(put(store, new byte[] {(byte) i, (byte) (i >> 8)}));
        }
        assertThat(store.listChunks()).hasSize(1100);
        stored.forEach(m -> dapr.deleteState("statestore", "blob-" + m.sha1(), null));
        clock.advance(GRACE.plusSeconds(1));

        DaprBlobStore.SweepReport report = store.sweep(GRACE, false);

        assertThat(report.orphaned()).isEqualTo(1100);
        assertThat(report.chunksDeleted()).isEqualTo(1100);
        assertThat(dapr.bindingObjects("blobs")).isEmpty();
    }

    @Test
    void sweepCountsChunksItCannotDeleteAndKeepsTheirUploadRecord() throws Exception {
        FaultyDaprClient faulty = new FaultyDaprClient(new InMemoryDaprClient());
        DaprBlobStore store = store(faulty, "");
        BlobManifest m = put(store, random(2 * CHUNK));
        faulty.delegate.deleteState("statestore", "blob-" + m.sha1(), null);
        clock.advance(GRACE.plusSeconds(1));
        faulty.failDeleteChunks = true;

        assertThat(store.sweep(GRACE, false)).isEqualTo(new DaprBlobStore.SweepReport(1, 0, 0, 0, 1, 0, 2));
        assertThat(faulty.delegate.stateKeys("statestore")).contains("upload-" + m.upload());

        faulty.failDeleteChunks = false;
        faulty.failDeleteState = true;
        assertThat(store.sweep(GRACE, false).chunksDeleted()).isEqualTo(2);
        assertThat(faulty.delegate.stateKeys("statestore")).contains("upload-" + m.upload());
    }

    @Test
    void sweepFailsLoudlyWhenTheBindingOrStateStoreCannotBeRead() throws Exception {
        FaultyDaprClient faulty = new FaultyDaprClient(new InMemoryDaprClient());
        DaprBlobStore store = store(faulty, "");
        put(store, random(CHUNK));
        faulty.failList = true;
        assertThatThrownBy(() -> store.sweep(GRACE, true)).isInstanceOf(DaprBlobStoreException.class)
                .hasMessageContaining("Could not list Dapr binding 'blobs'");

        faulty.failList = false;
        faulty.failGetPrefix = "upload-";
        assertThatThrownBy(() -> store.sweep(GRACE, true)).isInstanceOf(DaprBlobStoreException.class)
                .hasMessageContaining("Could not read upload record");
    }

    @Test
    void anEmptyListingAndSettingsDefaults() {
        InMemoryDaprClient dapr = new InMemoryDaprClient();
        DaprBlobStore store = new DaprBlobStore(dapr, DaprBlobStore.Settings.defaults());
        assertThat(store.sweep(GRACE, false)).isEqualTo(new DaprBlobStore.SweepReport(0, 0, 0, 0, 0, 0, 0));
        assertThat(store.settings().chunkSize()).isEqualTo(DaprBlobStore.DEFAULT_CHUNK_SIZE);
        assertThat(store.isHealthy()).isTrue();
        assertThat(store.delete("f".repeat(40))).isFalse();
        assertThat(store.usage()).isEqualTo(new DaprBlobStore.Usage(0, 0));
        dapr.saveState("statestore", "usage", "\"nonsense\"");
        assertThatThrownBy(store::usage).isInstanceOf(DaprBlobStoreException.class).hasMessageContaining("Corrupt");
    }

    private static void chunk(InMemoryDaprClient dapr, String keyMetadata, String name) {
        dapr.invokeBinding("blobs", "create", new byte[] {1}, Map.of(keyMetadata, name));
    }

    private DaprBlobStore store(org.artifactory.dapr.DaprClient dapr, String prefix) {
        return new DaprBlobStore(dapr, settings("fileName", prefix), clock);
    }

    private static DaprBlobStore.Settings settings(String keyMetadata, String prefix) {
        return new DaprBlobStore.Settings("statestore", "blobs", CHUNK, keyMetadata, prefix, Map.of(), true);
    }

    static BlobManifest put(DaprBlobStore store, byte[] content) throws IOException {
        TestBinaryStream stream = new TestBinaryStream(content);
        return store.put(stream.getStream(), () -> {
            stream.close();
            return new DaprBlobStore.Checksums(stream.getSha1(), stream.getSha2(), stream.getMd5());
        });
    }

    /** A clock tests move forward by hand. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2027-01-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
