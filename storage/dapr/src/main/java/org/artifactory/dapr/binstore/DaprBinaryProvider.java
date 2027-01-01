package org.artifactory.dapr.binstore;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.HttpDaprClient;
import org.jfrog.storage.binstore.annotation.BinaryProviderClassInfo;
import org.jfrog.storage.binstore.common.RangeAwareInputStream;
import org.jfrog.storage.binstore.common.StorageInfoImpl;
import org.jfrog.storage.binstore.exceptions.BinaryStorageException;
import org.jfrog.storage.binstore.ifc.BinaryStream;
import org.jfrog.storage.binstore.ifc.model.BinaryElement;
import org.jfrog.storage.binstore.ifc.model.BinaryElementHeaders;
import org.jfrog.storage.binstore.ifc.model.BinaryElementRequest;
import org.jfrog.storage.binstore.ifc.model.BinaryElementState;
import org.jfrog.storage.binstore.ifc.model.BinaryProvidersResponseMap;
import org.jfrog.storage.binstore.ifc.model.StorageInfo;
import org.jfrog.storage.binstore.providers.base.BinaryProviderBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Binary provider {@code type="dapr"}: binaries live behind the Dapr sidecar, their content in an output binding
 * (bindings.localstorage, bindings.aws.s3, bindings.azure.blobstorage, bindings.gcp.bucket, ...) and their record in a
 * state store. Registered through {@code META-INF/binarystore.properties}, so binarystore.xml selects it like any
 * stock provider; the stock chains stay the default. Example:
 * <pre>{@code
 * <config version="2">
 *     <chain><provider id="dapr" type="dapr"/></chain>
 *     <provider id="dapr" type="dapr">
 *         <stateStore>statestore</stateStore>
 *         <binding>blobs</binding>
 *     </provider>
 * </config>
 * }</pre>
 * The storage logic is {@link DaprBlobStore}: content as chunks of {@code chunkSize} bytes (one sidecar request carries
 * at most 4 MiB by default and binding data travels base64-encoded), an insert-only record per SHA-1, an upload record
 * per upload for the orphan sweep ({@link DaprBinstoreTool} {@code sweep}) and a usage record for
 * {@link #getStorageInfo()}.
 * <p>
 * Reads fetch only the chunks they need: {@code skip} moves over whole chunks without fetching them, and with
 * {@code artifactory.cloud.binary.store.range.support.enabled} a single-range request ({@code Range: bytes=a-b}, no
 * {@code If-Range}) gets a ranged stream starting at the chunk that holds byte {@code a}.
 * <p>
 * Parameters: {@code stateStore} (default {@code statestore}), {@code binding} ({@code blobs}), {@code chunkSize}
 * (bytes, 1048576), {@code keyMetadata} (the binding metadata naming an object: {@code fileName} for
 * localstorage, {@code key} for S3 and GCP, {@code blobName} for Azure), {@code keyPrefix} (empty),
 * {@code createMetadata} (extra metadata for writes as {@code k=v,k=v}, for example {@code decodeBase64=true} for
 * S3), {@code trackUsage} (true: keep the usage record), {@code maxSizeBytes} (0: unbounded; the total space the
 * storage info reports), {@code daprHttpEndpoint} (default from {@code DAPR_HTTP_ENDPOINT} / {@code DAPR_HTTP_PORT}),
 * {@code timeoutSeconds} (30).
 */
@BinaryProviderClassInfo(nativeName = "dapr")
public class DaprBinaryProvider extends BinaryProviderBase {

    static final int DEFAULT_CHUNK_SIZE = DaprBlobStore.DEFAULT_CHUNK_SIZE;
    private static final Logger log = LoggerFactory.getLogger(DaprBinaryProvider.class);
    private static final Pattern SINGLE_RANGE = Pattern.compile("^\\s*bytes\\s*=\\s*(\\d*)\\s*-\\s*(\\d*)\\s*$");

    private DaprClient dapr;
    private DaprBlobStore store;
    private long maxSizeBytes;

    /** Used by the binary store, which creates providers reflectively; the client comes from the parameters. */
    public DaprBinaryProvider() {
    }

    /** Uses {@code dapr} instead of a client built from the parameters. */
    DaprBinaryProvider(DaprClient dapr) {
        this.dapr = dapr;
    }

    @Override
    public void initialize() {
        super.initialize();
        DaprBlobStore.Settings settings = new DaprBlobStore.Settings(param("stateStore", "statestore"),
                param("binding", "blobs"), Integer.parseInt(param("chunkSize", Integer.toString(DEFAULT_CHUNK_SIZE))),
                param("keyMetadata", "fileName"), param("keyPrefix", ""), parseMetadata(param("createMetadata", "")),
                Boolean.parseBoolean(param("trackUsage", "true")));
        maxSizeBytes = Long.parseLong(param("maxSizeBytes", "0"));
        if (maxSizeBytes < 0) {
            throw new IllegalArgumentException("dapr binary provider: maxSizeBytes must not be negative, got "
                    + maxSizeBytes);
        }
        if (dapr == null) {
            Duration timeout = Duration.ofSeconds(Long.parseLong(param("timeoutSeconds", "30")));
            dapr = HttpDaprClient.fromEnvironment(System.getenv(), param("daprHttpEndpoint", ""), timeout);
        }
        store = new DaprBlobStore(dapr, settings);
        log.info("Dapr binary provider '{}': state store '{}', binding '{}', chunks of {} bytes", getId(),
                settings.stateStore(), settings.binding(), settings.chunkSize());
    }

    @Override
    public BinaryProvidersResponseMap exists(BinaryElementRequest request) {
        boolean present = call(() -> store.record(request.getSha1())).isPresent();
        addResponse(present ? BinaryElementState.PRESENT : BinaryElementState.NOT_PRESENT, request);
        if (!present) {
            return next().exists(request);
        }
        return request.response();
    }

    @Override
    public InputStream getStream(BinaryElementRequest request) {
        Optional<BlobManifest> found = call(() -> store.manifest(request.getSha1()));
        if (found.isEmpty()) {
            return next().getStream(request);
        }
        BlobManifest manifest = found.get();
        if (rangeSupported(request)) {
            long[] range = parseRange(request.getHeaders().get("Range"), manifest.length());
            if (range != null) {
                log.trace("Ranged read of {}: {} bytes from {}", manifest.sha1(), range[1], range[0]);
                return new RangeAwareInputStream(store.open(manifest, range[0], range[1]));
            }
        }
        return store.open(manifest, 0, manifest.length());
    }

    @Override
    public BinaryElement addStream(BinaryStream binaryStream) throws IOException {
        BlobManifest manifest;
        try (InputStream in = binaryStream.getStream()) {
            manifest = write(() -> store.put(in, () -> {
                // the binary stream completes its checksums once closed
                in.close();
                binaryStream.close();
                return new DaprBlobStore.Checksums(binaryStream.getSha1(), binaryStream.getSha2(),
                        binaryStream.getMd5());
            }));
        }
        return getCallbackService().createBinaryElement(manifest.sha1(), binaryStream.getSha2(),
                binaryStream.getMd5(), manifest.length(), binaryStream.getHeaders());
    }

    @Override
    public boolean delete(BinaryElementRequest request) {
        call(() -> store.delete(request.getSha1()));
        return next().delete(request);
    }

    /**
     * Used and free space from the usage record: total is {@code maxSizeBytes}, or unbounded without it. With
     * {@code trackUsage=false} the storage is reported as unbounded; when the sidecar cannot be read, as unknown.
     */
    @Override
    public StorageInfo getStorageInfo() {
        if (!store.settings().trackUsage()) {
            return INFINITE_STORAGE_INFO;
        }
        DaprBlobStore.Usage usage;
        try {
            usage = store.usage();
        } catch (DaprBlobStoreException e) {
            log.warn("Dapr binary provider '{}': no storage info: {}", getId(), e.getMessage());
            return UNKNOWN_STORAGE_INFO;
        }
        return storageInfo(usage.bytes(), maxSizeBytes);
    }

    static StorageInfo storageInfo(long used, long max) {
        // StorageInfoImpl(total, used, free, used %, free %), the order INFINITE_STORAGE_INFO is built with
        long usedSpace = Math.max(0, used);
        if (max <= 0) {
            return new StorageInfoImpl(Long.MAX_VALUE, usedSpace, Long.MAX_VALUE, 0, 100);
        }
        long free = Math.max(0, max - usedSpace);
        long usedPercent = Math.min(100, Math.round(usedSpace * 100.0 / max));
        return new StorageInfoImpl(max, usedSpace, free, usedPercent, 100 - usedPercent);
    }

    @Override
    public boolean isAccessible(Map<String, String> headers) {
        return store.isHealthy() && next().isAccessible(headers);
    }

    /** The blob store behind this provider (for tests and tools). */
    DaprBlobStore store() {
        return store;
    }

    private boolean rangeSupported(BinaryElementRequest request) {
        Map<String, String> headers = request.getHeaders();
        return headers != null && headers.containsKey("Range") && isValidRangeRequest(request)
                && !Boolean.parseBoolean(headers.get(BinaryElementHeaders.STORAGE_DISABLE_RANGE_SUPPORT
                .getHeaderName()));
    }

    /**
     * One {@code bytes=} range against content of {@code length} bytes as {offset, count}, or null when the header is
     * not one satisfiable range (the caller then streams everything and Artifactory applies the range itself).
     */
    static long[] parseRange(String header, long length) {
        Matcher m = header == null ? null : SINGLE_RANGE.matcher(header);
        if (m == null || !m.matches() || (m.group(1).isEmpty() && m.group(2).isEmpty())) {
            return null;
        }
        try {
            if (m.group(1).isEmpty()) {
                long suffix = Long.parseLong(m.group(2));
                if (suffix == 0 || length == 0) {
                    return null;
                }
                long count = Math.min(suffix, length);
                return new long[] {length - count, count};
            }
            long first = Long.parseLong(m.group(1));
            long last = m.group(2).isEmpty() ? length - 1 : Math.min(Long.parseLong(m.group(2)), length - 1);
            if (first >= length || last < first) {
                return null;
            }
            return new long[] {first, last - first + 1};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String param(String name, String defaultValue) {
        String value = getParam(name);
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    static Map<String, String> parseMetadata(String spec) {
        Map<String, String> metadata = new HashMap<>();
        for (String pair : spec.split(",")) {
            if (pair.isBlank()) {
                continue;
            }
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("dapr binary provider: createMetadata entry '" + pair.trim()
                        + "' is not key=value");
            }
            metadata.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
        }
        return metadata;
    }

    private interface StoreWrite<T> {
        T run() throws IOException;
    }

    /** Runs a blob store call, turning its failures into the binary store's exception. */
    private static <T> T call(Supplier<T> call) {
        try {
            return call.get();
        } catch (DaprBlobStoreException e) {
            throw new BinaryStorageException(e.getMessage(), e);
        }
    }

    private static <T> T write(StoreWrite<T> call) throws IOException {
        try {
            return call.run();
        } catch (DaprBlobStoreException e) {
            throw new BinaryStorageException(e.getMessage(), e);
        }
    }
}
