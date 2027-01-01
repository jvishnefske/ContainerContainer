package org.artifactory.dapr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The subset of daprd's HTTP API the fork calls, served on an ephemeral loopback port and backed by
 * {@link InMemoryDaprClient}: it lets tests drive {@link HttpDaprClient} over real HTTP with the network stubbed.
 * Status codes, headers and error documents copy what daprd 1.19.3 answered in spike 001, including the 4 MiB
 * request body limit.
 */
public final class FakeDaprdServer implements AutoCloseable {

    /** daprd's default --max-body-size. */
    public static final int MAX_BODY = 4 * 1024 * 1024;

    private final InMemoryDaprClient backend;
    private final HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();

    /** One request the server received. */
    public record Recorded(String method, String path, String query, Map<String, String> headers, byte[] body) {

        public String bodyAsString() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    public FakeDaprdServer(InMemoryDaprClient backend) throws IOException {
        this.backend = backend;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1.0/", this::handle);
        server.start();
    }

    public URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public InMemoryDaprClient backend() {
        return backend;
    }

    public List<Recorded> requests() {
        return List.copyOf(requests);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                byte[] body = readLimited(exchange.getRequestBody());
                Map<String, String> headers = new HashMap<>();
                exchange.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), String.join(",", v)));
                URI uri = exchange.getRequestURI();
                requests.add(new Recorded(exchange.getRequestMethod(), uri.getRawPath(), uri.getRawQuery(), headers,
                        body == null ? new byte[0] : body));
                if (body == null) {
                    error(exchange, 400, "ERR_MALFORMED_REQUEST", "failed deserializing HTTP body: stream too large");
                    return;
                }
                route(exchange, uri, body);
            } catch (DaprEtagMismatchException e) {
                error(exchange, 409, e.getErrorCode(), e.getMessage());
            } catch (DaprException e) {
                error(exchange, e.getStatus(), e.getErrorCode(), e.getMessage());
            }
        }
    }

    private void route(HttpExchange exchange, URI uri, byte[] body) throws IOException {
        String[] parts = uri.getRawPath().substring("/v1.0/".length()).split("/");
        String method = exchange.getRequestMethod();
        switch (parts[0]) {
            case "healthz" -> respond(exchange, backend.isHealthy() ? 204 : 500, new byte[0], null);
            case "state" -> state(exchange, method, parts, body);
            case "bindings" -> {
                JsonNode request = mapper.readTree(body);
                Map<String, String> metadata = new HashMap<>();
                request.path("metadata").fields()
                        .forEachRemaining(f -> metadata.put(f.getKey(), f.getValue().asText()));
                String operation = request.path("operation").asText();
                byte[] out;
                if (request.path("data").isObject() || "list".equals(operation)) {
                    JsonNode data = request.get("data");
                    out = backend.invokeBindingJson(dec(parts[1]), operation,
                            data == null || data.isNull() ? null : mapper.writeValueAsString(data), metadata);
                } else {
                    byte[] data = request.hasNonNull("data")
                            ? Base64.getDecoder().decode(request.get("data").asText()) : null;
                    out = backend.invokeBinding(dec(parts[1]), operation, data, metadata);
                }
                respond(exchange, out.length == 0 ? 204 : 200, out, "application/json");
            }
            case "publish" -> {
                Map<String, String> metadata = new HashMap<>();
                if (uri.getRawQuery() != null) {
                    for (String pair : uri.getRawQuery().split("&")) {
                        String[] kv = pair.split("=", 2);
                        metadata.put(dec(kv[0]).substring("metadata.".length()), dec(kv[1]));
                    }
                }
                if (!"pubsub".equals(dec(parts[1]))) {
                    error(exchange, 404, "ERR_PUBSUB_NOT_FOUND", "pubsub " + dec(parts[1]) + " is not found");
                    return;
                }
                backend.publish(dec(parts[1]), dec(parts[2]), body,
                        exchange.getRequestHeaders().getFirst("Content-Type"), metadata);
                respond(exchange, 204, new byte[0], null);
            }
            case "jobs" -> jobs(exchange, method, dec(parts[1]), body);
            default -> error(exchange, 404, "ERR_NOT_FOUND", "no route " + uri.getRawPath());
        }
    }

    private void jobs(HttpExchange exchange, String method, String name, byte[] body) throws IOException {
        switch (method) {
            case "POST" -> {
                JsonNode job = mapper.readTree(body);
                DaprJob parsed;
                try {
                    parsed = new DaprJob(text(job, "schedule"), text(job, "dueTime"),
                            job.hasNonNull("repeats") ? job.get("repeats").asInt() : null, text(job, "ttl"),
                            job.has("data") ? job.get("data").toString() : null);
                } catch (IllegalArgumentException e) {
                    error(exchange, 500, "DAPR_SCHEDULER_SCHEDULE_JOB", "job failed validation: " + e.getMessage());
                    return;
                }
                backend.scheduleJob(name, parsed, job.path("overwrite").asBoolean());
                respond(exchange, 204, new byte[0], null);
            }
            case "GET" -> {
                Optional<DaprJob> job = backend.getJob(name);
                if (job.isEmpty()) {
                    // what daprd 1.19.3 answers for an unknown job: 500, not 404
                    error(exchange, 500, "DAPR_SCHEDULER_GET_JOB", "failed to get job due to: rpc error: code = "
                            + "NotFound desc = job not found: " + name);
                    return;
                }
                ObjectNode doc = mapper.createObjectNode().put("name", name);
                DaprJob j = job.get();
                if (j.schedule() != null) {
                    doc.put("schedule", j.schedule());
                }
                if (j.dueTime() != null) {
                    doc.put("dueTime", j.dueTime());
                }
                if (j.repeats() != null) {
                    doc.put("repeats", j.repeats());
                }
                if (j.ttl() != null) {
                    doc.put("ttl", j.ttl());
                }
                if (j.dataJson() != null) {
                    doc.putObject("data").put("@type", "type.googleapis.com/google.protobuf.Value")
                            .set("value", mapper.readTree(j.dataJson()));
                }
                respond(exchange, 200, mapper.writeValueAsBytes(doc), "application/json");
            }
            case "DELETE" -> {
                backend.deleteJob(name);
                respond(exchange, 204, new byte[0], null);
            }
            default -> error(exchange, 405, "ERR_METHOD", method);
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private void state(HttpExchange exchange, String method, String[] parts, byte[] body) throws IOException {
        String store = dec(parts[1]);
        switch (method) {
            case "GET" -> {
                Optional<StateEntry> entry = backend.getState(store, dec(parts[2]));
                if (entry.isEmpty()) {
                    respond(exchange, 204, new byte[0], null);
                } else {
                    exchange.getResponseHeaders().add("ETag", entry.get().etag());
                    respond(exchange, 200, entry.get().valueJson().getBytes(StandardCharsets.UTF_8),
                            "application/json");
                }
            }
            case "POST" -> {
                for (JsonNode item : mapper.readTree(body)) {
                    String value = mapper.writeValueAsString(item.get("value"));
                    String etag = item.hasNonNull("etag") ? item.get("etag").asText() : null;
                    JsonNode ttl = item.path("metadata").path("ttlInSeconds");
                    if ("first-write".equals(item.path("options").path("concurrency").asText()) && etag == null) {
                        backend.insertState(store, item.get("key").asText(), value);
                    } else {
                        backend.saveState(store, item.get("key").asText(), value, etag,
                                ttl.isMissingNode() ? null : Duration.ofSeconds(Long.parseLong(ttl.asText())));
                    }
                }
                respond(exchange, 204, new byte[0], null);
            }
            case "DELETE" -> {
                backend.deleteState(store, dec(parts[2]), exchange.getRequestHeaders().getFirst("If-Match"));
                respond(exchange, 204, new byte[0], null);
            }
            default -> error(exchange, 405, "ERR_METHOD", method);
        }
    }

    private byte[] readLimited(InputStream in) throws IOException {
        byte[] body = in.readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }

    private void error(HttpExchange exchange, int status, String code, String message) throws IOException {
        ObjectNode doc = mapper.createObjectNode().put("errorCode", code).put("message", message);
        respond(exchange, status, mapper.writeValueAsBytes(doc), "application/json");
    }

    private static void respond(HttpExchange exchange, int status, byte[] body, String contentType)
            throws IOException {
        if (contentType != null) {
            exchange.getResponseHeaders().add("Content-Type", contentType);
        }
        exchange.sendResponseHeaders(status, status == 204 ? -1 : body.length);
        if (status != 204) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private static String dec(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
