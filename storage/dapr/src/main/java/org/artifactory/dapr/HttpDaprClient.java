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
import java.util.Base64;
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
    /** The jobs API, stable in 1.19 (v1.0-alpha1 still answers too). */
    private static final String JOBS = "/v1.0/jobs/";
    static final String GET_JOB_ERROR = "DAPR_SCHEDULER_GET_JOB";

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
        save(store, key, valueJson, false, null, null);
    }

    @Override
    public void insertState(String store, String key, String valueJson) {
        save(store, key, valueJson, true, null, null);
    }

    @Override
    public void saveState(String store, String key, String valueJson, String etag, Duration ttl) {
        save(store, key, valueJson, etag != null, etag, ttl);
    }

    private void save(String store, String key, String valueJson, boolean firstWrite, String etag, Duration ttl) {
        ArrayNode body = mapper.createArrayNode();
        ObjectNode item = body.addObject();
        item.put("key", key);
        item.set("value", parse(valueJson));
        if (etag != null) {
            item.put("etag", etag);
        }
        if (firstWrite) {
            item.putObject("options").put("concurrency", "first-write");
        }
        if (ttl != null) {
            item.putObject("metadata").put("ttlInSeconds", Long.toString(ttlSeconds(ttl)));
        }
        send(request("/v1.0/state/" + seg(store)).header("Content-Type", JSON)
                .POST(HttpRequest.BodyPublishers.ofByteArray(write(body))), "save state");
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
        return binding(binding, body, metadata);
    }

    @Override
    public byte[] invokeBindingJson(String binding, String operation, String dataJson, Map<String, String> metadata) {
        ObjectNode body = mapper.createObjectNode();
        body.put("operation", operation);
        if (dataJson != null) {
            body.set("data", parse(dataJson));
        }
        return binding(binding, body, metadata);
    }

    private byte[] binding(String binding, ObjectNode body, Map<String, String> metadata) {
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
    public void scheduleJob(String name, DaprJob job, boolean overwrite) {
        ObjectNode body = mapper.createObjectNode();
        putIfSet(body, "schedule", job.schedule());
        putIfSet(body, "dueTime", job.dueTime());
        if (job.repeats() != null) {
            body.put("repeats", job.repeats());
        }
        putIfSet(body, "ttl", job.ttl());
        if (job.dataJson() != null) {
            body.set("data", parse(job.dataJson()));
        }
        if (overwrite) {
            body.put("overwrite", true);
        }
        try {
            send(request(JOBS + seg(name)).header("Content-Type", JSON)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(write(body))), "schedule job " + name);
        } catch (DaprEtagMismatchException e) {
            // the scheduler answers AlreadyExists with 409, which send() reads as a state conflict
            throw new DaprJobExistsException(e.getMessage(), e.getErrorCode());
        }
    }

    @Override
    public Optional<DaprJob> getJob(String name) {
        HttpResponse<byte[]> response;
        try {
            response = send(request(JOBS + seg(name)).GET(), "get job " + name);
        } catch (DaprException e) {
            // daprd 1.19 answers an unknown job with 500 DAPR_SCHEDULER_GET_JOB "... NotFound ...", not 404
            if (e.getStatus() == 404 || (GET_JOB_ERROR.equals(e.getErrorCode()) && e.getMessage().contains(
                    "NotFound"))) {
                return Optional.empty();
            }
            throw e;
        }
        JsonNode job = readTree(response.body());
        JsonNode data = job.path("data");
        // the sidecar wraps data as a protobuf Any: {"@type": "...Value", "value": <the JSON document>}
        JsonNode value = data.has("value") ? data.get("value") : data;
        return Optional.of(new DaprJob(text(job, "schedule"), text(job, "dueTime"),
                job.hasNonNull("repeats") ? job.get("repeats").asInt() : null, text(job, "ttl"),
                value.isMissingNode() || value.isNull() ? null : value.toString()));
    }

    @Override
    public void deleteJob(String name) {
        send(request(JOBS + seg(name)).DELETE(), "delete job " + name);
    }

    @Override
    public boolean isHealthy() {
        try {
            // the outbound check: /v1.0/healthz also waits for the app channel (--app-port), which answers 500
            // until the application listens, while the building blocks the client calls already work (1.19.3)
            HttpResponse<byte[]> response = http.send(request("/v1.0/healthz/outbound").GET().build(),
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

    private JsonNode readTree(byte[] body) {
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw new DaprException("Dapr sidecar answered a document that is not JSON: " + e.getMessage(), e);
        }
    }

    private static void putIfSet(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    /** Dapr's ttlInSeconds: whole seconds, rounded up, at least one. */
    static long ttlSeconds(Duration ttl) {
        long seconds = ttl.toSeconds() + (ttl.toNanosPart() > 0 ? 1 : 0);
        return Math.max(1, seconds);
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
