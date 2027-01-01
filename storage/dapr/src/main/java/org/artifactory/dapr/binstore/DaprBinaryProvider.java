package org.artifactory.dapr.binstore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprEtagMismatchException;
import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.StateEntry;
import org.jfrog.storage.binstore.annotation.BinaryProviderClassInfo;
import org.jfrog.storage.binstore.exceptions.BinaryStorageException;
import org.jfrog.storage.binstore.ifc.BinaryStream;
import org.jfrog.storage.binstore.ifc.model.BinaryElement;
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
import java.util.UUID;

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
 * One sidecar request carries at most 4 MiB by default (daprd {@code --max-body-size}, spike 001) and binding data
 * travels base64-encoded, so content is written as chunks of {@code chunkSize} bytes (1 MiB by default) under a
 * fresh upload id; only once the whole stream is stored and its SHA-1 known is the record
 * {@code <keyPrefix>blob-<sha1>} inserted, insert-only. A second upload of the same content loses the insert and
 * removes its own chunks, so the record always points at complete content. Reads stream chunk by chunk.
 * <p>
 * Parameters: {@code stateStore} (default {@code statestore}), {@code binding} ({@code blobs}), {@code chunkSize}
 * (bytes, 1048576), {@code keyMetadata} (the binding metadata naming an object: {@code fileName} for
 * localstorage, {@code key} for S3 and GCP, {@code blobName} for Azure), {@code keyPrefix} (empty),
 * {@code createMetadata} (extra metadata for writes as {@code k=v,k=v}, for example {@code decodeBase64=true} for
 * S3), {@code daprHttpEndpoint} (default from {@code DAPR_HTTP_ENDPOINT} / {@code DAPR_HTTP_PORT}),
 * {@code timeoutSeconds} (30).
 */
@BinaryProviderClassInfo(nativeName = "dapr")
public class DaprBinaryProvider extends BinaryProviderBase {

    static final int DEFAULT_CHUNK_SIZE = 1024 * 1024;
    private static final Logger log = LoggerFactory.getLogger(DaprBinaryProvider.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DaprClient dapr;
    private String stateStore;
    private String binding;
    private int chunkSize;
    private String keyMetadata;
    private String keyPrefix;
    private Map<String, String> createMetadata;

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
        stateStore = param("stateStore", "statestore");
        binding = param("binding", "blobs");
        keyMetadata = param("keyMetadata", "fileName");
        keyPrefix = param("keyPrefix", "");
        chunkSize = Integer.parseInt(param("chunkSize", Integer.toString(DEFAULT_CHUNK_SIZE)));
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("dapr binary provider: chunkSize must be positive, got " + chunkSize);
        }
        createMetadata = parseMetadata(param("createMetadata", ""));
        if (dapr == null) {
            Duration timeout = Duration.ofSeconds(Long.parseLong(param("timeoutSeconds", "30")));
            dapr = HttpDaprClient.fromEnvironment(System.getenv(), param("daprHttpEndpoint", ""), timeout);
        }
        log.info("Dapr binary provider '{}': state store '{}', binding '{}', chunks of {} bytes", getId(), stateStore,
                binding, chunkSize);
    }

    @Override
    public BinaryProvidersResponseMap exists(BinaryElementRequest request) {
        boolean present = manifest(request.getSha1()).isPresent();
        addResponse(present ? BinaryElementState.PRESENT : BinaryElementState.NOT_PRESENT, request);
        if (!present) {
            return next().exists(request);
        }
        return request.response();
    }

    @Override
    public InputStream getStream(BinaryElementRequest request) {
        Optional<BlobManifest> manifest = manifest(request.getSha1()).map(DaprBinaryProvider::readManifest);
        if (manifest.isEmpty()) {
            return next().getStream(request);
        }
        return new ChunkInputStream(manifest.get());
    }

    @Override
    public BinaryElement addStream(BinaryStream binaryStream) throws IOException {
        String upload = UUID.randomUUID().toString();
        int chunks = 0;
        long length = 0;
        try {
            try (InputStream in = binaryStream.getStream()) {
                byte[] chunk;
                while ((chunk = in.readNBytes(chunkSize)).length > 0) {
                    dapr.invokeBinding(binding, "create", chunk, createMeta(chunkName(upload, chunks)));
                    chunks++;
                    length += chunk.length;
                }
            }
            binaryStream.close();
        } catch (IOException | RuntimeException e) {
            deleteChunks(upload, chunks);
            if (e instanceof DaprException) {
                throw new BinaryStorageException("Could not store a binary through Dapr binding '" + binding + "': "
                        + e.getMessage(), e);
            }
            throw e;
        }
        String sha1 = binaryStream.getSha1();
        if (sha1 == null) {
            deleteChunks(upload, chunks);
            throw new BinaryStorageException("The binary stream gave no SHA-1 after it was fully read");
        }
        BlobManifest manifest = new BlobManifest(BlobManifest.VERSION, sha1, binaryStream.getSha2(),
                binaryStream.getMd5(), length, chunkSize, chunks, upload);
        try {
            dapr.insertState(stateStore, recordKey(sha1), MAPPER.writeValueAsString(manifest));
            log.trace("Stored {} ({} bytes, {} chunks) through Dapr", sha1, length, chunks);
        } catch (DaprEtagMismatchException e) {
            log.debug("Binary {} is already stored through Dapr; dropping the duplicate upload {}", sha1, upload);
            deleteChunks(upload, chunks);
        } catch (DaprException e) {
            deleteChunks(upload, chunks);
            throw new BinaryStorageException("Could not record binary " + sha1 + " in Dapr state store '"
                    + stateStore + "': " + e.getMessage(), e);
        }
        return getCallbackService().createBinaryElement(sha1, binaryStream.getSha2(), binaryStream.getMd5(), length,
                binaryStream.getHeaders());
    }

    @Override
    public boolean delete(BinaryElementRequest request) {
        String sha1 = request.getSha1();
        Optional<StateEntry> entry = manifest(sha1);
        if (entry.isPresent()) {
            BlobManifest manifest = readManifest(entry.get());
            try {
                dapr.deleteState(stateStore, recordKey(sha1), entry.get().etag());
                deleteChunks(manifest.upload(), manifest.chunks());
            } catch (DaprEtagMismatchException e) {
                log.warn("Binary {} changed in Dapr state store '{}' while deleting it; left in place", sha1,
                        stateStore);
            }
        }
        return next().delete(request);
    }

    @Override
    public StorageInfo getStorageInfo() {
        return INFINITE_STORAGE_INFO;
    }

    @Override
    public boolean isAccessible(Map<String, String> headers) {
        return dapr.isHealthy() && next().isAccessible(headers);
    }

    private Optional<StateEntry> manifest(String sha1) {
        try {
            return dapr.getState(stateStore, recordKey(sha1));
        } catch (DaprException e) {
            throw new BinaryStorageException("Could not read the record of " + sha1 + " from Dapr state store '"
                    + stateStore + "': " + e.getMessage(), e);
        }
    }

    private static BlobManifest readManifest(StateEntry entry) {
        try {
            return MAPPER.readValue(entry.valueJson(), BlobManifest.class);
        } catch (JsonProcessingException e) {
            throw new BinaryStorageException("Corrupt Dapr binary record " + entry.key() + ": "
                    + e.getOriginalMessage(), e);
        }
    }

    private void deleteChunks(String upload, int chunks) {
        for (int i = 0; i < chunks; i++) {
            String name = chunkName(upload, i);
            try {
                dapr.invokeBinding(binding, "delete", null, Map.of(keyMetadata, name));
            } catch (DaprException e) {
                log.warn("Could not delete chunk {} from Dapr binding '{}': {}", name, binding, e.getMessage());
            }
        }
    }

    private Map<String, String> createMeta(String name) {
        Map<String, String> metadata = new HashMap<>(createMetadata);
        metadata.put(keyMetadata, name);
        return metadata;
    }

    String recordKey(String sha1) {
        return keyPrefix + "blob-" + sha1;
    }

    String chunkName(String upload, int index) {
        return keyPrefix + upload + "." + index;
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

    /** The content of one stored binary, fetched from the binding one chunk at a time. */
    private final class ChunkInputStream extends InputStream {
        private final BlobManifest manifest;
        private int next;
        private byte[] current = new byte[0];
        private int pos;

        ChunkInputStream(BlobManifest manifest) {
            this.manifest = manifest;
        }

        @Override
        public int read() throws IOException {
            if (!fill()) {
                return -1;
            }
            return current[pos++] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (!fill()) {
                return -1;
            }
            int n = Math.min(len, current.length - pos);
            System.arraycopy(current, pos, b, off, n);
            pos += n;
            return n;
        }

        private boolean fill() throws IOException {
            while (pos >= current.length) {
                if (next >= manifest.chunks()) {
                    return false;
                }
                String name = chunkName(manifest.upload(), next);
                try {
                    current = dapr.invokeBinding(binding, "get", null, Map.of(keyMetadata, name));
                } catch (DaprException e) {
                    throw new IOException("Could not read chunk " + name + " of " + manifest.sha1()
                            + " from Dapr binding '" + binding + "': " + e.getMessage(), e);
                }
                next++;
                pos = 0;
            }
            return true;
        }
    }
}
