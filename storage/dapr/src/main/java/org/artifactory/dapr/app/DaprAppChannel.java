package org.artifactory.dapr.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/**
 * The application side of the sidecar: the HTTP endpoints daprd calls ({@code --app-port}). A small JDK
 * {@link HttpServer} of its own, not the web application's servlet container, because daprd calls fixed root paths
 * ({@code /job/<name>}, {@code /dapr/subscribe}) that Artifactory's context path ({@code /artifactory}) and its
 * security filters would get in the way of. Bind it to loopback: only the sidecar calls it.
 * <ul>
 *     <li>{@code POST /job/<name>}: a trigger of the Dapr job {@code name}; the body is the job's data. 200
 *     acknowledges it; a handler failure answers 500, which makes the scheduler retry per the job's failure policy
 *     (by default 3 more times, 1 s apart); an unknown job answers 404.</li>
 *     <li>{@code GET /dapr/subscribe}: the programmatic subscriptions, read by daprd once when it connects to the
 *     application. Register every subscription before the sidecar starts.</li>
 *     <li>{@code POST <route>}: one CloudEvent of a subscription, answered with {@code SUCCESS}, {@code RETRY} or
 *     {@code DROP}; a handler failure answers {@code RETRY}.</li>
 *     <li>{@code POST <route>} of a bulk subscription: a batch of entries, answered with one status per entry.</li>
 * </ul>
 */
public final class DaprAppChannel implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DaprAppChannel.class);
    private static final String JOB_PREFIX = "/job/";

    /** How a subscriber answers one delivery. */
    public enum DeliveryStatus { SUCCESS, RETRY, DROP }

    /** Receives the triggers of one Dapr job. */
    @FunctionalInterface
    public interface JobHandler {
        /** @param dataJson the job's data (JSON), or null when it has none */
        void onTrigger(String jobName, String dataJson) throws Exception;
    }

    /** Receives the CloudEvents of one subscription. */
    @FunctionalInterface
    public interface EventHandler {
        DeliveryStatus onEvent(JsonNode cloudEvent) throws Exception;
    }

    /** One entry of a bulk delivery: {@code event} is the CloudEvent. */
    public record BulkEntry(String entryId, JsonNode event) {
    }

    /** Receives the batches of one bulk subscription and answers a status per entry id. */
    @FunctionalInterface
    public interface BulkHandler {
        Map<String, DeliveryStatus> onBatch(List<BulkEntry> entries) throws Exception;
    }

    /** A programmatic subscription; {@code maxMessages} > 0 makes it a bulk subscription. */
    public record Subscription(String pubsub, String topic, String route, int maxMessages, int maxAwaitMillis) {
    }

    private final HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, JobHandler> jobs = new ConcurrentHashMap<>();
    private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();
    private final Map<String, Object> routes = new ConcurrentHashMap<>();

    private DaprAppChannel(HttpServer server) {
        this.server = server;
    }

    /**
     * Starts the channel on {@code address} (port 0: an ephemeral port).
     *
     * @param executor runs the handlers; null for the server's calling thread
     */
    public static DaprAppChannel start(InetSocketAddress address, Executor executor) throws IOException {
        HttpServer server = HttpServer.create(address, 0);
        DaprAppChannel channel = new DaprAppChannel(server);
        server.createContext("/", channel::handle);
        server.setExecutor(executor);
        server.start();
        log.info("Dapr application channel listening on {}", server.getAddress());
        return channel;
    }

    /** The port the channel listens on (the sidecar's {@code --app-port}). */
    public int port() {
        return server.getAddress().getPort();
    }

    /** Routes the triggers of job {@code name} to {@code handler}. */
    public void onJob(String name, JobHandler handler) {
        jobs.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(handler, "handler"));
    }

    /** Subscribes {@code handler} to {@code topic} of {@code pubsub}, delivered on {@code route}. */
    public void subscribe(String pubsub, String topic, String route, EventHandler handler) {
        register(new Subscription(pubsub, topic, route, 0, 0), handler);
    }

    /**
     * Subscribes {@code handler} to batches of {@code topic}: at most {@code maxMessages} per batch, waiting at most
     * {@code maxAwaitMillis} to fill one. Components without native bulk support get Dapr's default bulker.
     */
    public void bulkSubscribe(String pubsub, String topic, String route, int maxMessages, int maxAwaitMillis,
            BulkHandler handler) {
        if (maxMessages < 1) {
            throw new IllegalArgumentException("maxMessages must be at least 1");
        }
        register(new Subscription(pubsub, topic, route, maxMessages, maxAwaitMillis), handler);
    }

    /** The registered subscriptions, as daprd reads them. */
    public List<Subscription> subscriptions() {
        return List.copyOf(subscriptions);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void register(Subscription subscription, Object handler) {
        Objects.requireNonNull(handler, "handler");
        if (!subscription.route().startsWith("/") || subscription.route().startsWith(JOB_PREFIX)
                || subscription.route().startsWith("/dapr/")) {
            throw new IllegalArgumentException("Subscription route must be an absolute path outside /job/ and "
                    + "/dapr/: " + subscription.route());
        }
        if (routes.putIfAbsent(subscription.route(), handler) != null) {
            throw new IllegalArgumentException("Route already subscribed: " + subscription.route());
        }
        subscriptions.add(subscription);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getRawPath();
            String method = exchange.getRequestMethod();
            byte[] body = exchange.getRequestBody().readAllBytes();
            if ("GET".equals(method) && "/dapr/subscribe".equals(path)) {
                respond(exchange, 200, mapper.writeValueAsBytes(subscriptionDocument()));
            } else if ("POST".equals(method) && path.startsWith(JOB_PREFIX)) {
                job(exchange, URLDecoder.decode(path.substring(JOB_PREFIX.length()), StandardCharsets.UTF_8), body);
            } else if ("POST".equals(method) && routes.containsKey(path)) {
                delivery(exchange, routes.get(path), body);
            } else {
                respond(exchange, 404, new byte[0]);
            }
        }
    }

    private void job(HttpExchange exchange, String name, byte[] body) throws IOException {
        JobHandler handler = jobs.get(name);
        if (handler == null) {
            log.warn("Trigger of unknown Dapr job '{}'", name);
            respond(exchange, 404, new byte[0]);
            return;
        }
        try {
            handler.onTrigger(name, body.length == 0 ? null : new String(body, StandardCharsets.UTF_8));
            respond(exchange, 200, new byte[0]);
        } catch (Exception e) {
            log.warn("Dapr job '{}' trigger failed; the scheduler retries per the job's failure policy", name, e);
            respond(exchange, 500, new byte[0]);
        }
    }

    private void delivery(HttpExchange exchange, Object handler, byte[] body) throws IOException {
        JsonNode request;
        try {
            request = mapper.readTree(body);
        } catch (IOException e) {
            request = null;
        }
        if (request == null || !request.isObject()) {
            // not a CloudEvent: redelivery cannot fix it
            log.warn("Dropping a delivery that is not a JSON object ({} bytes)", body.length);
            respond(exchange, 200, mapper.writeValueAsBytes(mapper.createObjectNode().put("status", "DROP")));
            return;
        }
        if (handler instanceof BulkHandler bulk) {
            respond(exchange, 200, mapper.writeValueAsBytes(bulk(bulk, request)));
            return;
        }
        DeliveryStatus status;
        try {
            status = ((EventHandler) handler).onEvent(request);
        } catch (Exception e) {
            log.warn("Subscriber failed on event {}; asking for redelivery", request.path("id").asText(), e);
            status = DeliveryStatus.RETRY;
        }
        ObjectNode answer = mapper.createObjectNode().put("status", status.name());
        respond(exchange, 200, mapper.writeValueAsBytes(answer));
    }

    private ObjectNode bulk(BulkHandler handler, JsonNode request) {
        List<BulkEntry> entries = new ArrayList<>();
        for (JsonNode entry : request.path("entries")) {
            entries.add(new BulkEntry(entry.path("entryId").asText(), entry.path("event")));
        }
        Map<String, DeliveryStatus> statuses;
        try {
            statuses = handler.onBatch(entries);
        } catch (Exception e) {
            log.warn("Bulk subscriber failed on a batch of {}; asking for redelivery", entries.size(), e);
            statuses = Map.of();
        }
        ObjectNode answer = mapper.createObjectNode();
        ArrayNode out = answer.putArray("statuses");
        for (BulkEntry entry : entries) {
            DeliveryStatus status = statuses.getOrDefault(entry.entryId(), DeliveryStatus.RETRY);
            out.addObject().put("entryId", entry.entryId()).put("status", status.name());
        }
        return answer;
    }

    private ArrayNode subscriptionDocument() {
        ArrayNode doc = mapper.createArrayNode();
        for (Subscription s : subscriptions) {
            ObjectNode node = doc.addObject().put("pubsubname", s.pubsub()).put("topic", s.topic())
                    .put("route", s.route());
            if (s.maxMessages() > 0) {
                Map<String, Object> bulk = new LinkedHashMap<>();
                bulk.put("enabled", true);
                bulk.put("maxMessagesCount", s.maxMessages());
                bulk.put("maxAwaitDurationMs", s.maxAwaitMillis());
                node.set("bulkSubscribe", mapper.valueToTree(bulk));
            }
        }
        return doc;
    }

    private static void respond(HttpExchange exchange, int status, byte[] body) throws IOException {
        if (body.length > 0) {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
        }
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }
}
