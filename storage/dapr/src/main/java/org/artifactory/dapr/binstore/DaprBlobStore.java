package org.artifactory.dapr.binstore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.StateEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Content-addressed binaries behind a Dapr sidecar: content as chunk objects in an output binding, one record per
 * binary in a state store. This is the storage logic of {@link DaprBinaryProvider} without binary-store-core, so the
 * command line tool ({@link DaprBinstoreTool}) runs it with Jackson and SLF4J only.
 * <p>
 * Keys (all under {@code keyPrefix}):
 * <ul>
 *     <li>{@code blob-<sha1>}: the {@link BlobManifest} of a stored binary, written insert-only once its content is
 *     complete, so it always points at whole content;</li>
 *     <li>{@code upload-<id>}: the {@link UploadRecord} of one upload, written before its first chunk and given the
 *     SHA-1 before the manifest insert. It lets {@link #sweep} tell the chunks of live binaries, uploads still in
 *     progress and orphans (a process that died mid-upload, a duplicate or delete whose chunk removal failed)
 *     apart, with the binding listing as the only scan;</li>
 *     <li>{@code usage}: bytes and binaries stored, for the binary store's storage info (when {@code trackUsage});
 *     updated with etag compare-and-set, so concurrent writers never lose an update.</li>
 * </ul>
 * Chunk objects are {@code <keyPrefix><upload id>.<index>}.
 */
public final class DaprBlobStore {

    /** The default chunk size: 1 MiB, 1.4 MiB as base64, well under daprd's default 4 MiB request limit. */
    public static final int DEFAULT_CHUNK_SIZE = 1024 * 1024;
    /** The default grace period of {@link #sweep}: uploads younger than this are never touched. */
    public static final Duration DEFAULT_SWEEP_GRACE = Duration.ofHours(24);
    static final String USAGE_KEY = "usage";
    private static final int USAGE_ATTEMPTS = 64;
    private static final int LIST_PAGE = 1000;
    private static final Logger log = LoggerFactory.getLogger(DaprBlobStore.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DaprClient dapr;
    private final Settings settings;
    private final Clock clock;
    private final Pattern chunkPattern;
    private int listPage = LIST_PAGE;

    /**
     * Where and how binaries are stored.
     *
     * @param stateStore     the state store component holding records
     * @param binding        the output binding component holding chunks
     * @param chunkSize      bytes per chunk object
     * @param keyMetadata    the binding metadata naming an object ({@code fileName}, {@code key}, {@code blobName})
     * @param keyPrefix      prefix of every state key and chunk object
     * @param createMetadata extra metadata of chunk writes ({@code decodeBase64=true} for S3)
     * @param trackUsage     keep the {@code usage} record up to date
     */
    public record Settings(String stateStore, String binding, int chunkSize, String keyMetadata, String keyPrefix,
                           Map<String, String> createMetadata, boolean trackUsage) {

        public Settings {
            Objects.requireNonNull(stateStore, "stateStore");
            Objects.requireNonNull(binding, "binding");
            Objects.requireNonNull(keyMetadata, "keyMetadata");
            Objects.requireNonNull(keyPrefix, "keyPrefix");
            if (chunkSize <= 0) {
                throw new IllegalArgumentException("dapr binary provider: chunkSize must be positive, got "
                        + chunkSize);
            }
            createMetadata = Map.copyOf(createMetadata);
        }

        /** The defaults: {@code statestore}, {@code blobs}, 1 MiB chunks, {@code fileName}, no prefix, usage on. */
        public static Settings defaults() {
            return new Settings("statestore", "blobs", DEFAULT_CHUNK_SIZE, "fileName", "", Map.of(), true);
        }
    }

    /** The checksums of a fully read stream. */
    public record Checksums(String sha1, String sha2, String md5) {
    }

    /** Gives the checksums of the content once {@link #put} has read the whole stream. */
    @FunctionalInterface
    public interface ChecksumSource {
        Checksums get() throws IOException;
    }

    /** Bytes and binaries stored through this store since usage tracking began. */
    public record Usage(long bytes, long binaries) {
    }

    /**
     * The state record of one upload.
     *
     * @param v       format version (1)
     * @param started when the upload began, epoch milliseconds
     * @param sha1    the content's SHA-1 once fully read, else null
     * @param chunks  chunk objects written (set together with {@code sha1})
     */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record UploadRecord(int v, long started, String sha1, int chunks) {
    }

    /**
     * The outcome of one {@link #sweep}, counted per upload id found in the binding.
     *
     * @param uploads       upload ids with at least one chunk object
     * @param live          uploads a binary's record points at
     * @param inProgress    orphan candidates younger than the grace period, left alone
     * @param unowned       chunk groups with no upload record (written by another prefix or by phase 1), left alone
     * @param orphaned      uploads no record points at, older than the grace period
     * @param chunksDeleted chunk objects removed (0 on a dry run)
     * @param failures      chunk objects that could not be removed
     */
    public record SweepReport(int uploads, int live, int inProgress, int unowned, int orphaned, int chunksDeleted,
                              int failures) {
    }

    public DaprBlobStore(DaprClient dapr, Settings settings) {
        this(dapr, settings, Clock.systemUTC());
    }

    DaprBlobStore(DaprClient dapr, Settings settings, Clock clock) {
        this.dapr = Objects.requireNonNull(dapr, "dapr");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.chunkPattern = Pattern.compile("(?:^|/)" + Pattern.quote(settings.keyPrefix())
                + "([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.(\\d+)$");
    }

    /** Objects per listing page asked of an object store (1000, the S3 maximum); smaller in tests. */
    void setListPage(int listPage) {
        this.listPage = listPage;
    }

    public Settings settings() {
        return settings;
    }

    /** True when the sidecar answers. */
    public boolean isHealthy() {
        return dapr.isHealthy();
    }

    /** The record of {@code sha1} with its etag, or empty when it is not stored. */
    public Optional<StateEntry> record(String sha1) {
        try {
            return dapr.getState(settings.stateStore(), recordKey(sha1));
        } catch (DaprException e) {
            throw new DaprBlobStoreException("Could not read the record of " + sha1 + " from Dapr state store '"
                    + settings.stateStore() + "': " + e.getMessage(), e);
        }
    }

    /** The manifest of {@code sha1}, or empty when it is not stored. */
    public Optional<BlobManifest> manifest(String sha1) {
        return record(sha1).map(DaprBlobStore::readManifest);
    }

    /**
     * Stores the content of {@code in}. Chunks go out as they are read; {@code checksums} is asked once the stream is
     * exhausted. A second upload of content already stored keeps the first copy and removes its own chunks.
     *
     * @return the manifest now recorded for the content (the earlier one for a duplicate)
     * @throws IOException            when {@code in} fails (nothing is left behind)
     * @throws DaprBlobStoreException when the sidecar fails or the stream has no SHA-1
     */
    public BlobManifest put(InputStream in, ChecksumSource checksums) throws IOException {
        String upload = UUID.randomUUID().toString();
        long started = clock.millis();
        try {
            dapr.saveState(settings.stateStore(), uploadKey(upload), json(new UploadRecord(1, started, null, 0)));
        } catch (DaprException e) {
            throw new DaprBlobStoreException("Could not record an upload in Dapr state store '"
                    + settings.stateStore() + "': " + e.getMessage(), e);
        }
        int chunks = 0;
        long length = 0;
        try {
            byte[] chunk;
            while ((chunk = in.readNBytes(settings.chunkSize())).length > 0) {
                dapr.invokeBinding(settings.binding(), "create", chunk, createMeta(chunkName(upload, chunks)));
                chunks++;
                length += chunk.length;
            }
        } catch (IOException | RuntimeException e) {
            abandon(upload, chunks);
            if (e instanceof DaprException) {
                throw new DaprBlobStoreException("Could not store a binary through Dapr binding '"
                        + settings.binding() + "': " + e.getMessage(), e);
            }
            throw e;
        }
        Checksums sums;
        try {
            sums = checksums.get();
        } catch (IOException | RuntimeException e) {
            abandon(upload, chunks);
            throw e;
        }
        if (sums == null || sums.sha1() == null) {
            abandon(upload, chunks);
            throw new DaprBlobStoreException("The binary stream gave no SHA-1 after it was fully read", null);
        }
        String sha1 = sums.sha1();
        BlobManifest manifest = new BlobManifest(BlobManifest.VERSION, sha1, sums.sha2(), sums.md5(), length,
                settings.chunkSize(), chunks, upload);
        try {
            dapr.saveState(settings.stateStore(), uploadKey(upload), json(new UploadRecord(1, started, sha1, chunks)));
            dapr.insertState(settings.stateStore(), recordKey(sha1), json(manifest));
        } catch (DaprException e) {
            Optional<BlobManifest> existing = existingAfterFailedInsert(sha1);
            if (existing.isPresent() && existing.get().upload().equals(upload)) {
                log.debug("Insert of {} reported {} but the record is ours; keeping it", sha1, e.getMessage());
            } else if (existing.isPresent() || e instanceof DaprEtagMismatchException) {
                // state.sqlite answers a duplicate insert with 409, state.postgresql with 500 "no item was updated"
                log.debug("Binary {} is already stored through Dapr; dropping the duplicate upload {}", sha1, upload);
                abandon(upload, chunks);
                return existing.orElse(manifest);
            } else {
                abandon(upload, chunks);
                throw new DaprBlobStoreException("Could not record binary " + sha1 + " in Dapr state store '"
                        + settings.stateStore() + "': " + e.getMessage(), e);
            }
        }
        log.trace("Stored {} ({} bytes, {} chunks) through Dapr", sha1, length, chunks);
        addUsage(length, 1);
        return manifest;
    }

    /**
     * The content of {@code manifest} from byte {@code offset}, at most {@code count} bytes (clipped to the content
     * length). Only the chunks holding the requested bytes are fetched, one at a time, and {@code skip} moves over
     * whole chunks without fetching them.
     */
    public InputStream open(BlobManifest manifest, long offset, long count) {
        if (offset < 0 || count < 0) {
            throw new IllegalArgumentException("offset and count must not be negative: " + offset + ", " + count);
        }
        long start = Math.min(offset, manifest.length());
        long end = Math.min(manifest.length(), start + Math.min(count, manifest.length() - start));
        return new ChunkInputStream(manifest, start, end);
    }

    /**
     * Deletes the record of {@code sha1}, then its chunks and upload record. A record that changed since it was read
     * is left in place.
     *
     * @return true when a record was deleted
     */
    public boolean delete(String sha1) {
        Optional<StateEntry> entry = record(sha1);
        if (entry.isEmpty()) {
            return false;
        }
        BlobManifest manifest = readManifest(entry.get());
        try {
            dapr.deleteState(settings.stateStore(), recordKey(sha1), entry.get().etag());
        } catch (DaprEtagMismatchException e) {
            log.warn("Binary {} changed in Dapr state store '{}' while deleting it; left in place", sha1,
                    settings.stateStore());
            return false;
        }
        abandon(manifest.upload(), manifest.chunks());
        addUsage(-manifest.length(), -1);
        return true;
    }

    /** The usage record, zero when nothing was counted yet. */
    public Usage usage() {
        try {
            return dapr.getState(settings.stateStore(), key(USAGE_KEY)).map(e -> read(e.valueJson(), Usage.class))
                    .orElse(new Usage(0, 0));
        } catch (DaprException e) {
            throw new DaprBlobStoreException("Could not read the usage record from Dapr state store '"
                    + settings.stateStore() + "': " + e.getMessage(), e);
        }
    }

    /**
     * Removes orphan chunks: chunk objects of uploads that no binary's record points at and that began more than
     * {@code grace} ago. Chunk objects without an upload record are counted as unowned and never removed. An upload
     * still running after {@code grace} would lose its chunks, so {@code grace} must exceed the longest upload.
     *
     * @param dryRun count only, remove nothing
     */
    public SweepReport sweep(Duration grace, boolean dryRun) {
        Map<String, SortedSet<Integer>> uploads = listChunks();
        int live = 0;
        int inProgress = 0;
        int unowned = 0;
        int orphaned = 0;
        int deleted = 0;
        int failures = 0;
        long now = clock.millis();
        for (Map.Entry<String, SortedSet<Integer>> group : uploads.entrySet()) {
            String upload = group.getKey();
            Optional<UploadRecord> record = uploadRecord(upload);
            if (record.isEmpty()) {
                unowned++;
                continue;
            }
            String sha1 = record.get().sha1();
            if (sha1 != null && manifest(sha1).map(m -> m.upload().equals(upload)).orElse(false)) {
                live++;
                continue;
            }
            if (now - record.get().started() < grace.toMillis()) {
                inProgress++;
                continue;
            }
            orphaned++;
            if (dryRun) {
                continue;
            }
            int failed = deleteChunks(upload, group.getValue());
            deleted += group.getValue().size() - failed;
            failures += failed;
            if (failed == 0) {
                deleteUploadRecord(upload);
            }
        }
        SweepReport report = new SweepReport(uploads.size(), live, inProgress, unowned, orphaned, deleted, failures);
        log.info("Dapr binary sweep{}: {}", dryRun ? " (dry run)" : "", report);
        return report;
    }

    /** Every chunk object in the binding, grouped by upload id. */
    Map<String, SortedSet<Integer>> listChunks() {
        Map<String, SortedSet<Integer>> uploads = new TreeMap<>();
        String marker = "";
        while (true) {
            ObjectNode request = MAPPER.createObjectNode().put("prefix", settings.keyPrefix())
                    .put("maxResults", listPage).put("marker", marker);
            JsonNode page;
            try {
                page = MAPPER.readTree(dapr.invokeBindingJson(settings.binding(), "list", request.toString(),
                        Map.of()));
            } catch (IOException | DaprException e) {
                throw new DaprBlobStoreException("Could not list Dapr binding '" + settings.binding() + "': "
                        + e.getMessage(), e);
            }
            if (page == null || page.isArray()) {
                // bindings.localstorage: one array of absolute paths, no paging
                if (page != null) {
                    page.forEach(name -> addChunk(uploads, name.asText()));
                }
                return uploads;
            }
            String last = marker;
            for (JsonNode object : page.path("Contents")) {
                last = object.path("Key").asText();
                addChunk(uploads, last);
            }
            if (!page.path("IsTruncated").asBoolean(false) || last.equals(marker)) {
                return uploads;
            }
            String next = page.path("NextMarker").asText("");
            marker = next.isEmpty() ? last : next;
        }
    }

    private void addChunk(Map<String, SortedSet<Integer>> uploads, String name) {
        Matcher m = chunkPattern.matcher(name);
        if (m.find()) {
            uploads.computeIfAbsent(m.group(1), u -> new TreeSet<>()).add(Integer.parseInt(m.group(2)));
        }
    }

    private Optional<UploadRecord> uploadRecord(String upload) {
        try {
            return dapr.getState(settings.stateStore(), uploadKey(upload))
                    .map(e -> read(e.valueJson(), UploadRecord.class));
        } catch (DaprException e) {
            throw new DaprBlobStoreException("Could not read upload record " + upload + ": " + e.getMessage(), e);
        }
    }

    private Optional<BlobManifest> existingAfterFailedInsert(String sha1) {
        try {
            return manifest(sha1);
        } catch (DaprBlobStoreException e) {
            return Optional.empty();
        }
    }

    /** Removes the chunks of an upload nothing points at, then its upload record once every chunk is gone. */
    private void abandon(String upload, int chunks) {
        SortedSet<Integer> indexes = new TreeSet<>();
        for (int i = 0; i < chunks; i++) {
            indexes.add(i);
        }
        if (deleteChunks(upload, indexes) == 0) {
            deleteUploadRecord(upload);
        }
    }

    /** @return the number of chunks that could not be deleted */
    private int deleteChunks(String upload, SortedSet<Integer> indexes) {
        int failed = 0;
        for (int i : indexes) {
            String name = chunkName(upload, i);
            try {
                dapr.invokeBinding(settings.binding(), "delete", null, Map.of(settings.keyMetadata(), name));
            } catch (DaprException e) {
                failed++;
                log.warn("Could not delete chunk {} from Dapr binding '{}': {}", name, settings.binding(),
                        e.getMessage());
            }
        }
        return failed;
    }

    private void deleteUploadRecord(String upload) {
        try {
            dapr.deleteState(settings.stateStore(), uploadKey(upload), null);
        } catch (DaprException e) {
            log.warn("Could not delete upload record {} from Dapr state store '{}': {}", upload,
                    settings.stateStore(), e.getMessage());
        }
    }

    /** Adds to the usage record with etag compare-and-set, retrying on contention; gives up with a warning. */
    private void addUsage(long bytes, long binaries) {
        if (!settings.trackUsage()) {
            return;
        }
        String store = settings.stateStore();
        String key = key(USAGE_KEY);
        DaprException last = null;
        for (int attempt = 0; attempt < USAGE_ATTEMPTS; attempt++) {
            try {
                Optional<StateEntry> current = dapr.getState(store, key);
                if (current.isEmpty()) {
                    dapr.insertState(store, key, json(new Usage(bytes, binaries)));
                } else {
                    Usage usage = read(current.get().valueJson(), Usage.class);
                    dapr.saveState(store, key, json(new Usage(usage.bytes() + bytes,
                            usage.binaries() + binaries)), current.get().etag(), null);
                }
                return;
            } catch (DaprException e) {
                last = e;
                LockSupport.parkNanos(ThreadLocalRandom.current().nextLong(1_000_000L * (1 + attempt % 8)));
            }
        }
        log.warn("Could not update the Dapr binary usage record after {} attempts ({} bytes, {} binaries): {}",
                USAGE_ATTEMPTS, bytes, binaries, last.getMessage());
    }

    private Map<String, String> createMeta(String name) {
        Map<String, String> metadata = new HashMap<>(settings.createMetadata());
        metadata.put(settings.keyMetadata(), name);
        return metadata;
    }

    String recordKey(String sha1) {
        return key("blob-" + sha1);
    }

    String uploadKey(String upload) {
        return key("upload-" + upload);
    }

    String chunkName(String upload, int index) {
        return settings.keyPrefix() + upload + "." + index;
    }

    private String key(String name) {
        return settings.keyPrefix() + name;
    }

    static BlobManifest readManifest(StateEntry entry) {
        try {
            return MAPPER.readValue(entry.valueJson(), BlobManifest.class);
        } catch (JsonProcessingException e) {
            throw new DaprBlobStoreException("Corrupt Dapr binary record " + entry.key() + ": "
                    + e.getOriginalMessage(), e);
        }
    }

    private static <T> T read(String json, Class<T> type) {
        try {
            return MAPPER.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new DaprBlobStoreException("Corrupt Dapr record (" + type.getSimpleName() + "): "
                    + e.getOriginalMessage(), e);
        }
    }

    private static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise " + value, e);
        }
    }

    /** Bytes {@code [position, end)} of one stored binary, fetched from the binding one chunk at a time. */
    private final class ChunkInputStream extends InputStream {
        private final BlobManifest manifest;
        private final long end;
        private long position;
        private int index = -1;
        private byte[] current;

        ChunkInputStream(BlobManifest manifest, long start, long end) {
            this.manifest = manifest;
            this.position = start;
            this.end = end;
        }

        @Override
        public int read() throws IOException {
            if (position >= end) {
                return -1;
            }
            int offset = fill();
            position++;
            return current[offset] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return 0;
            }
            if (position >= end) {
                return -1;
            }
            int offset = fill();
            int n = (int) Math.min(Math.min(len, current.length - offset), end - position);
            System.arraycopy(current, offset, b, off, n);
            position += n;
            return n;
        }

        @Override
        public long skip(long n) {
            long skipped = Math.max(0, Math.min(n, end - position));
            position += skipped;
            return skipped;
        }

        /**
         * The bytes left in the chunk holding the read position, fetching that chunk first if needed: Artifactory
         * calls {@code available()} to load a ranged stream and takes 0 to mean "not ranged" (it then skips the
         * range start itself, past the end of the ranged content).
         */
        @Override
        public int available() throws IOException {
            if (position >= end) {
                return 0;
            }
            int offset = fill();
            return (int) Math.min(current.length - offset, end - position);
        }

        /** Loads the chunk holding {@code position}; returns the position's offset in it. */
        private int fill() throws IOException {
            int wanted = (int) (position / manifest.chunkSize());
            int offset = (int) (position % manifest.chunkSize());
            if (wanted != index) {
                String name = chunkName(manifest.upload(), wanted);
                try {
                    current = dapr.invokeBinding(settings.binding(), "get", null,
                            Map.of(settings.keyMetadata(), name));
                } catch (DaprException e) {
                    throw new IOException("Could not read chunk " + name + " of " + manifest.sha1()
                            + " from Dapr binding '" + settings.binding() + "': " + e.getMessage(), e);
                }
                index = wanted;
                if (current.length <= offset) {
                    index = -1;
                    throw new IOException("Chunk " + name + " of " + manifest.sha1() + " holds " + current.length
                            + " bytes, expected more than " + offset);
                }
            }
            return offset;
        }
    }
}
