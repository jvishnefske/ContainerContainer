package org.artifactory.dapr;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A real self-hosted Dapr scheduler service (the jobs API's backend: embedded etcd in a temp directory) for the *IT
 * tests. The binary comes from the {@code scheduler.path} system property; without it the test fails (it is never
 * skipped). Self-hosted Dapr needs this process next to daprd for jobs; on Kubernetes the Dapr control plane runs it.
 */
public final class DaprScheduler implements AutoCloseable {

    private final Process process;
    private final Path log;
    private final int port;

    private DaprScheduler(Process process, Path log, int port) {
        this.process = process;
        this.log = log;
        this.port = port;
    }

    public static DaprScheduler start() throws IOException, InterruptedException {
        String binary = System.getProperty("scheduler.path", "");
        if (binary.isBlank() || !Files.isExecutable(Path.of(binary))) {
            throw new IllegalStateException("scheduler.path must name the Dapr scheduler binary (got '" + binary
                    + "'); run with -Pdapr-it -Dscheduler.path=/path/to/scheduler");
        }
        Path dir = Files.createTempDirectory("dapr-scheduler-it");
        int port = Daprd.freePort();
        int healthz = Daprd.freePort();
        List<String> command = List.of(binary, "--listen-address", "127.0.0.1", "--port", Integer.toString(port),
                "--healthz-listen-address", "127.0.0.1", "--healthz-port", Integer.toString(healthz),
                "--enable-metrics=false", "--etcd-data-dir", dir.resolve("etcd").toString(),
                "--etcd-client-listen-address", "127.0.0.1", "--etcd-client-port",
                Integer.toString(Daprd.freePort()), "--etcd-initial-cluster",
                "dapr-scheduler-server-0=http://127.0.0.1:" + Daprd.freePort(), "--log-level", "info");
        Path log = dir.resolve("scheduler.log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        DaprScheduler scheduler = new DaprScheduler(process, log, port);
        scheduler.awaitHealthy(healthz, Duration.ofSeconds(60));
        return scheduler;
    }

    /** The address daprd's {@code --scheduler-host-address} takes. */
    public String address() {
        return "127.0.0.1:" + port;
    }

    public String log() throws IOException {
        return Files.readString(log, StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws InterruptedException {
        process.destroy();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    private void awaitHealthy(int healthz, Duration timeout) throws IOException, InterruptedException {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + healthz + "/healthz"))
                .timeout(Duration.ofSeconds(2)).GET().build();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("scheduler exited with " + process.exitValue() + ":\n" + log());
            }
            try {
                if (http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() / 100 == 2) {
                    return;
                }
            } catch (IOException e) {
                // not listening yet
            }
            Thread.sleep(200);
        }
        close();
        throw new IllegalStateException("scheduler not healthy after " + timeout + ":\n" + log());
    }
}
