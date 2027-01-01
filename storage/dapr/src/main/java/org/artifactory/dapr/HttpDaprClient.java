package org.artifactory.dapr;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * {@link DaprClient} over the sidecar's HTTP API (v1.0), with the JDK HTTP client and Jackson only: no Dapr SDK, gRPC,
 * Netty or Reactor on the classpath (spike 001 measured 43 jars for the SDK, with gRPC and protobuf versions that
 * differ from the WAR's).
 */
public final class HttpDaprClient implements DaprClient {

    /** Dapr's API token header, sent when {@code DAPR_API_TOKEN} is set. */
    static final String API_TOKEN_HEADER = "dapr-api-token";
    private static final String JSON = "application/json";

    private final URI base;
    private final String apiToken;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * @param base     the sidecar's HTTP endpoint, for example {@code http://127.0.0.1:3500}
     * @param apiToken the sidecar's API token, or null when the sidecar has none
     * @param timeout  per-request timeout
     */
    public HttpDaprClient(URI base, String apiToken, Duration timeout) {
        this.base = Objects.requireNonNull(base, "base");
        this.apiToken = apiToken == null || apiToken.isBlank() ? null : apiToken;
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        // HTTP/1.1: the sidecar is plain HTTP on loopback; no h2c upgrade round trip.
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(timeout).build();
    }

    /**
     * A client for the sidecar Dapr injects next to the application, configured the way the Dapr SDKs are:
     * {@code DAPR_HTTP_ENDPOINT}, else {@code http://127.0.0.1:$DAPR_HTTP_PORT} (port 3500 by default), and
     * {@code DAPR_API_TOKEN}. A non-blank {@code endpointOverride} wins over the environment.
     */
    public static HttpDaprClient fromEnvironment(Map<String, String> env, String endpointOverride, Duration timeout) {
        String endpoint = endpointOverride;
        if (endpoint == null || endpoint.isBlank()) {
            endpoint = env.get("DAPR_HTTP_ENDPOINT");
        }
        if (endpoint == null || endpoint.isBlank()) {
            String port = env.getOrDefault("DAPR_HTTP_PORT", "3500");
            endpoint = "http://127.0.0.1:" + port.trim();
        }
        return new HttpDaprClient(URI.create(stripTrailingSlash(endpoint.trim())), env.get("DAPR_API_TOKEN"), timeout);
    }

    /** The sidecar endpoint this client calls. */
    public URI getBase() {
        return base;
    }

    @Override
    public Optional<StateEntry> getState(String store, String key) {
        HttpResponse<byte[]> response = send(request("/v1.0/state/" + seg(store) + "/" + seg(key)).GET(), "get state");
        if (response.statusCode() == 204 || response.body().length == 0) {
            return Optional.empty();
        }
        String etag = response.headers().firstValue("ETag").orElse("");
        return Optional.of(new StateEntry(key, new String(response.body(), StandardCharsets.UTF_8), etag));
    }

    @Override
    public void saveState(String store, String key, String valueJson) {
        save(store, key, valueJson, false);
    }

    @Override
    public void insertState(String store, String key, String valueJson) {
        save(store, key, valueJson, true);
    }

    @Override
    public void saveState(String store, String key, String valueJson, String etag) {
        Objects.requireNonNull(etag, "etag");
        ArrayNode body = mapper.createArrayNode();
        stateItem(body.addObject(), key, valueJson, etag, true);
        send(request("/v1.0/state/" + seg(store)).header("Content-Type", JSON)
                .POST(HttpRequest.BodyPublishers.ofByteArray(write(body))), "save state");
    }

    private void save(String store, String key, String valueJson, boolean insertOnly) {
        ArrayNode body = mapper.createArrayNode();
        stateItem(body.addObject(), key, valueJson, null, insertOnly);
        send(request("/v1.0/state/" + seg(store)).header("Content-Type", JSON)
                .POST(HttpRequest.BodyPublishers.ofByteArray(write(body))), "save state");
    }

    /** A state request item; first-write with an etag checks it, first-write without one is insert-only. */
    private void stateItem(ObjectNode item, String key, String valueJson, String etag, boolean firstWrite) {
        item.put("key", key);
        if (valueJson != null) {
            item.set("value", parse(valueJson));
        }
        if (etag != null) {
            item.put("etag", etag);
        }
        if (firstWrite) {
            item.putObject("options").put("concurrency", "first-write");
        }
    }

    @Override
    public List<StateEntry> getBulkState(String store, List<String> keys) {
        List<StateEntry> entries = new ArrayList<>();
        if (keys.isEmpty()) {
            return entries;
        }
        ObjectNode body = mapper.createObjectNode();
        ArrayNode keyArray = body.putArray("keys");
        keys.forEach(keyArray::add);
        byte[] response = send(request("/v1.0/state/" + seg(store) + "/bulk").header("Content-Type", JSON)
                .POST(HttpRequest.BodyPublishers.ofByteArray(write(body))), "get bulk state").body();
        JsonNode items;
        try {
            items = mapper.readTree(response);
        } catch (IOException e) {
            throw new DaprException("Dapr get bulk state returned no JSON: " + e.getMessage(), e);
        }
        for (JsonNode item : items) {
            if (item.hasNonNull("error")) {
                throw new DaprException("Dapr get bulk state failed for key " + item.path("key").asText() + ": "
                        + item.get("error").asText(), 500, "ERR_STATE_BULK_GET");
            }
            if (item.hasNonNull("data")) {
                entries.add(new StateEntry(item.get("key").asText(), item.get("data").toString(),
                        item.path("etag").asText("")));
            }
        }
        return entries;
    }

    @Override
    public void transact(String store, List<StateOperation> operations) {
        if (operations.isEmpty()) {
            return;
        }
        ObjectNode body = mapper.createObjectNode();
        ArrayNode ops = body.putArray("operations");
        for (StateOperation op : operations) {
            ObjectNode item = ops.addObject();
            item.put("operation", op.kind() == StateOperation.Kind.DELETE ? "delete" : "upsert");
            boolean firstWrite = op.kind() == StateOperation.Kind.INSERT || op.etag() != null;
            stateItem(item.putObject("request"), op.key(), op.valueJson(), op.etag(), firstWrite);
        }
        try {
            send(request("/v1.0/state/" + seg(store) + "/transaction").header("Content-Type", JSON)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(write(body))), "state transaction");
        } catch (DaprException e) {
            if (TRANSACTION_ERROR.equals(e.getErrorCode()) && e.getMessage().contains("etag mismatch")) {
                throw new DaprEtagMismatchException(e.getMessage(), TRANSACTION_ERROR);
            }
            throw e;
        }
    }

    @Override
    public void deleteState(String store, String key, String etag) {
        HttpRequest.Builder builder = request("/v1.0/state/" + seg(store) + "/" + seg(key)).DELETE();
        if (etag != null) {
            builder.header("If-Match", etag);
        }
        send(builder, "delete state");
    }

    @Override
    public byte[] invokeBinding(String binding, String operation, byte[] data, Map<String, String> metadata) {
        ObjectNode body = mapper.createObjectNode();
        body.put("operation", operation);
        if (data != null) {
            body.put("data", Base64.getEncoder().encodeToString(data));
        }
        ObjectNode meta = body.putObject("metadata");
        metadata.forEach(meta::put);
        return send(request("/v1.0/bindings/" + seg(binding)).header("Content-Type", JSON)
                .POST(HttpRequest.BodyPublishers.ofByteArray(write(body))), "invoke binding " + binding).body();
    }

    @Override
    public void publish(String pubsub, String topic, byte[] body, String contentType, Map<String, String> metadata) {
        StringJoiner query = new StringJoiner("&", "?", "").setEmptyValue("");
        metadata.forEach((k, v) -> query.add("metadata." + q(k) + "=" + q(v)));
        send(request("/v1.0/publish/" + seg(pubsub) + "/" + seg(topic) + query)
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)), "publish to " + pubsub + "/" + topic);
    }

    @Override
    public boolean isHealthy() {
        try {
            HttpResponse<byte[]> response = http.send(request("/v1.0/healthz").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            return response.statusCode() / 100 == 2;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private HttpRequest.Builder request(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout);
        if (apiToken != null) {
            builder.header(API_TOKEN_HEADER, apiToken);
        }
        return builder;
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder builder, String what) {
        HttpResponse<byte[]> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new DaprException("Dapr sidecar at " + base + " unreachable (" + what + "): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DaprException("Interrupted while calling the Dapr sidecar (" + what + ")", e);
        }
        int status = response.statusCode();
        if (status / 100 == 2) {
            return response;
        }
        String errorCode = null;
        String message = new String(response.body(), StandardCharsets.UTF_8);
        try {
            JsonNode error = mapper.readTree(response.body());
            if (error != null && error.isObject()) {
                errorCode = error.path("errorCode").asText(null);
                message = error.path("message").asText(message);
            }
        } catch (IOException e) {
            // not a Dapr error document: keep the raw body as the message
        }
        String text = "Dapr " + what + " failed: HTTP " + status + (errorCode == null ? "" : " " + errorCode) + ": "
                + message;
        if (status == 409) {
            throw new DaprEtagMismatchException(text, errorCode);
        }
        throw new DaprException(text, status, errorCode);
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("State value is not JSON: " + e.getOriginalMessage(), e);
        }
    }

    private byte[] write(JsonNode node) {
        try {
            return mapper.writeValueAsBytes(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise a Jackson tree", e);
        }
    }

    /** A URL path segment: percent-encoded, spaces as %20. */
    private static String seg(String value) {
        return q(value).replace("+", "%20");
    }

    private static String q(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
