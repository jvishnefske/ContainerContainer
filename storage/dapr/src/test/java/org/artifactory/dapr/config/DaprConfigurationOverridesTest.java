package org.artifactory.dapr.config;

import org.artifactory.dapr.DaprException;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** D6: system property overrides from a configuration store, over real HTTP to a fake daprd. */
class DaprConfigurationOverridesTest {

    private FakeDaprdServer daprd;
    private InMemoryDaprClient backend;
    private final List<Map<String, String>> changes = new CopyOnWriteArrayList<>();
    private DaprConfigurationOverrides overrides;

    @BeforeEach
    void start() throws IOException {
        backend = new InMemoryDaprClient();
        daprd = new FakeDaprdServer(backend);
        overrides = new DaprConfigurationOverrides(new HttpDaprClient(daprd.endpoint(), null, Duration.ofSeconds(5)),
                "configstore", changes::add);
    }

    @AfterEach
    void stop() {
        overrides.close();
        daprd.close();
    }

    @Test
    void loadKeepsOnlyArtifactoryProperties() {
        backend.putConfiguration("configstore", "artifactory.search.maxResults", "77");
        backend.putConfiguration("configstore", "feature.x", "not ours");

        assertThat(overrides.load()).containsExactlyEntriesOf(Map.of("artifactory.search.maxResults", "77"));
        assertThat(overrides.current()).containsOnlyKeys("artifactory.search.maxResults");
        assertThat(changes).isEmpty();
    }

    @Test
    void loadFailsWhenTheStoreIsMissing() {
        assertThatThrownBy(() -> overrides.load())
                .isInstanceOf(DaprException.class)
                .hasMessageContaining("'configstore'")
                .hasMessageContaining("not found");
    }

    @Test
    void pollTellsTheListenerOnlyAboutChanges() {
        backend.putConfiguration("configstore", "artifactory.a", "1");
        overrides.load();

        assertThat(overrides.poll()).isFalse();
        backend.putConfiguration("configstore", "artifactory.a", "2");
        assertThat(overrides.poll()).isTrue();
        backend.removeConfiguration("configstore", "artifactory.a");
        assertThat(overrides.poll()).isTrue();
        assertThat(overrides.poll()).isFalse();

        assertThat(changes).containsExactly(Map.of("artifactory.a", "2"), Map.of());
    }

    @Test
    void aFailedPollKeepsTheLastValues() {
        backend.putConfiguration("configstore", "artifactory.a", "1");
        overrides.load();
        daprd.close();

        assertThat(overrides.poll()).isFalse();
        assertThat(overrides.current()).containsEntry("artifactory.a", "1");
        assertThat(changes).isEmpty();
    }

    @Test
    void startPollsOnADaemonThreadUntilClosed() throws InterruptedException {
        backend.putConfiguration("configstore", "artifactory.a", "1");
        overrides.load();
        overrides.start(Duration.ofMillis(20));
        overrides.start(Duration.ofMillis(20));

        backend.putConfiguration("configstore", "artifactory.a", "2");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (changes.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(changes).first().isEqualTo(Map.of("artifactory.a", "2"));
        assertThat(Thread.getAllStackTraces().keySet()).anyMatch(
                t -> t.getName().equals("dapr-configuration-configstore") && t.isDaemon());

        overrides.close();
        overrides.close();
        int seen = changes.size();
        backend.putConfiguration("configstore", "artifactory.a", "3");
        Thread.sleep(100);
        assertThat(changes).hasSize(seen);
    }

    @Test
    void aZeroIntervalNeverPolls() throws InterruptedException {
        backend.putConfiguration("configstore", "artifactory.a", "1");
        overrides.load();
        overrides.start(Duration.ZERO);

        backend.putConfiguration("configstore", "artifactory.a", "2");
        Thread.sleep(100);
        assertThat(changes).isEmpty();
    }
}
