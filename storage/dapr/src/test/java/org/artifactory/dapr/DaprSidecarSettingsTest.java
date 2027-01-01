package org.artifactory.dapr;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D6: the Dapr seams are off by default and read their settings from system.yaml keys. */
class DaprSidecarSettingsTest {

    private static DaprSidecarSettings settings(Map<String, String> values) {
        return DaprSidecarSettings.from(k -> Optional.ofNullable(values.get(k)));
    }

    @Test
    void offWithDefaultsWhenNothingIsSet() {
        DaprSidecarSettings s = settings(Map.of());

        assertThat(s.secretsEnabled()).isFalse();
        assertThat(s.configurationEnabled()).isFalse();
        assertThat(s.secretName()).isEqualTo("artifactory");
        assertThat(s.timeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(s.startupWait()).isEqualTo(Duration.ofSeconds(60));
        assertThat(s.configurationPoll()).isEqualTo(Duration.ofSeconds(30));
        assertThat(s.client(Map.of()).getBase()).isEqualTo(URI.create("http://127.0.0.1:3500"));
    }

    @Test
    void readsEveryKey() {
        DaprSidecarSettings s = settings(Map.of(
                DaprSidecarSettings.SECRETS_STORE, " kubernetes ",
                DaprSidecarSettings.SECRETS_NAME, "rt",
                DaprSidecarSettings.CONFIGURATION_STORE, "configstore",
                DaprSidecarSettings.CONFIGURATION_POLL_SECONDS, "0",
                DaprSidecarSettings.ENDPOINT, "http://sidecar:3501/",
                DaprSidecarSettings.TIMEOUT_MILLIS, "250",
                DaprSidecarSettings.STARTUP_WAIT_SECONDS, "2"));

        assertThat(s.secretsEnabled()).isTrue();
        assertThat(s.secretStore()).isEqualTo("kubernetes");
        assertThat(s.secretName()).isEqualTo("rt");
        assertThat(s.configurationEnabled()).isTrue();
        assertThat(s.configurationStore()).isEqualTo("configstore");
        assertThat(s.configurationPoll()).isZero();
        assertThat(s.timeout()).isEqualTo(Duration.ofMillis(250));
        assertThat(s.startupWait()).isEqualTo(Duration.ofSeconds(2));
        assertThat(s.client(Map.of("DAPR_HTTP_PORT", "1")).getBase()).isEqualTo(URI.create("http://sidecar:3501"));
    }

    @Test
    void blankValuesAreUnset() {
        DaprSidecarSettings s = settings(Map.of(DaprSidecarSettings.SECRETS_STORE, "  ",
                DaprSidecarSettings.TIMEOUT_MILLIS, ""));

        assertThat(s.secretsEnabled()).isFalse();
        assertThat(s.timeout()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void rejectsBadNumbers() {
        assertThatThrownBy(() -> settings(Map.of(DaprSidecarSettings.TIMEOUT_MILLIS, "soon")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(DaprSidecarSettings.TIMEOUT_MILLIS);
        assertThatThrownBy(() -> settings(Map.of(DaprSidecarSettings.CONFIGURATION_POLL_SECONDS, "-1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");
    }

    @Test
    void awaitHealthyWaitsForTheSidecar() {
        InMemoryDaprClient client = new InMemoryDaprClient();
        client.setHealthy(false);
        List<Duration> sleeps = new ArrayList<>();
        settings(Map.of()).awaitHealthy(client, d -> {
            sleeps.add(d);
            if (sleeps.size() == 3) {
                client.setHealthy(true);
            }
        });

        assertThat(sleeps).hasSize(3).allMatch(d -> d.equals(Duration.ofMillis(250)));
    }

    @Test
    void awaitHealthyGivesUpAtTheDeadline() {
        InMemoryDaprClient client = new InMemoryDaprClient();
        client.setHealthy(false);

        assertThatThrownBy(() -> settings(Map.of(DaprSidecarSettings.STARTUP_WAIT_SECONDS, "0"))
                .awaitHealthy(client, d -> { }))
                .isInstanceOf(DaprException.class)
                .hasMessageContaining("not healthy after 0 s");
    }

    @Test
    void awaitHealthyStopsWhenInterrupted() {
        InMemoryDaprClient client = new InMemoryDaprClient();
        client.setHealthy(false);

        assertThatThrownBy(() -> settings(Map.of()).awaitHealthy(client, d -> {
            throw new InterruptedException();
        })).isInstanceOf(DaprException.class).hasMessageContaining("Interrupted");
        assertThat(Thread.interrupted()).isTrue();
    }

    @Test
    void threadSleeperSleeps() throws InterruptedException {
        long start = System.nanoTime();
        DaprSidecarSettings.Sleeper.THREAD.sleep(Duration.ofMillis(20));
        assertThat(System.nanoTime() - start).isGreaterThanOrEqualTo(Duration.ofMillis(20).toNanos());
    }
}
