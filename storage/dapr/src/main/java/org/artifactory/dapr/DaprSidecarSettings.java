package org.artifactory.dapr;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Where the sidecar is and which secret and configuration stores the fork reads, from {@code system.yaml} keys (or
 * their {@code JF_} environment variables, for example {@code JF_SHARED_DAPR_SECRETS_STORE}). Both seams are off
 * unless their store is named; with them off the stock files are the only source, as before.
 *
 * <ul>
 *     <li>{@code shared.dapr.secrets.store}: the secret store component (S10); empty = off;</li>
 *     <li>{@code shared.dapr.secrets.name}: the secret holding the overrides, default {@code artifactory};</li>
 *     <li>{@code shared.dapr.configuration.store}: the configuration store component (S11); empty = off;</li>
 *     <li>{@code shared.dapr.configuration.pollSeconds}: how often changed items are read again, default 30;
 *     0 reads them only at startup and when the system properties are reloaded;</li>
 *     <li>{@code shared.dapr.endpoint}: the sidecar's HTTP endpoint, default {@code DAPR_HTTP_ENDPOINT} or
 *     {@code http://127.0.0.1:$DAPR_HTTP_PORT} (3500);</li>
 *     <li>{@code shared.dapr.timeoutMillis}: per-request timeout, default 5000;</li>
 *     <li>{@code shared.dapr.startupWaitSeconds}: how long startup waits for the sidecar to become healthy, default
 *     60 (the sidecar may start after the application).</li>
 * </ul>
 */
public record DaprSidecarSettings(String endpoint, Duration timeout, Duration startupWait, String secretStore,
        String secretName, String configurationStore, Duration configurationPoll) {

    public static final String SECRETS_STORE = "shared.dapr.secrets.store";
    public static final String SECRETS_NAME = "shared.dapr.secrets.name";
    public static final String CONFIGURATION_STORE = "shared.dapr.configuration.store";
    public static final String CONFIGURATION_POLL_SECONDS = "shared.dapr.configuration.pollSeconds";
    public static final String ENDPOINT = "shared.dapr.endpoint";
    public static final String TIMEOUT_MILLIS = "shared.dapr.timeoutMillis";
    public static final String STARTUP_WAIT_SECONDS = "shared.dapr.startupWaitSeconds";

    public static final String DEFAULT_SECRET_NAME = "artifactory";

    /** Reads the settings through {@code config} (for example {@code SysConfig::get}). */
    public static DaprSidecarSettings from(Function<String, Optional<String>> config) {
        return new DaprSidecarSettings(
                text(config, ENDPOINT, ""),
                Duration.ofMillis(number(config, TIMEOUT_MILLIS, 5000)),
                Duration.ofSeconds(number(config, STARTUP_WAIT_SECONDS, 60)),
                text(config, SECRETS_STORE, ""),
                text(config, SECRETS_NAME, DEFAULT_SECRET_NAME),
                text(config, CONFIGURATION_STORE, ""),
                Duration.ofSeconds(number(config, CONFIGURATION_POLL_SECONDS, 30)));
    }

    public boolean secretsEnabled() {
        return !secretStore.isEmpty();
    }

    public boolean configurationEnabled() {
        return !configurationStore.isEmpty();
    }

    /** A client for the configured sidecar; {@code env} supplies {@code DAPR_HTTP_*} and {@code DAPR_API_TOKEN}. */
    public HttpDaprClient client(Map<String, String> env) {
        return HttpDaprClient.fromEnvironment(env, endpoint, timeout);
    }

    /**
     * Waits until {@code client} reports healthy, up to {@link #startupWait()}.
     *
     * @throws DaprException when the sidecar is still not healthy at the deadline
     */
    public void awaitHealthy(DaprClient client, Sleeper sleeper) {
        long deadline = System.nanoTime() + startupWait.toNanos();
        while (!client.isHealthy()) {
            if (System.nanoTime() >= deadline) {
                throw new DaprException("Dapr sidecar not healthy after " + startupWait.toSeconds() + " s ("
                        + STARTUP_WAIT_SECONDS + ")", null);
            }
            try {
                sleeper.sleep(Duration.ofMillis(250));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DaprException("Interrupted while waiting for the Dapr sidecar", e);
            }
        }
    }

    /** {@link Thread#sleep}, replaceable in tests. */
    @FunctionalInterface
    public interface Sleeper {
        Sleeper THREAD = d -> Thread.sleep(d.toMillis());

        void sleep(Duration duration) throws InterruptedException;
    }

    private static String text(Function<String, Optional<String>> config, String key, String def) {
        return config.apply(key).map(String::trim).filter(v -> !v.isEmpty()).orElse(def);
    }

    private static long number(Function<String, Optional<String>> config, String key, long def) {
        String value = text(config, key, "");
        if (value.isEmpty()) {
            return def;
        }
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 0) {
                throw new IllegalArgumentException(key + " must not be negative: " + value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " is not a number: " + value, e);
        }
    }
}
