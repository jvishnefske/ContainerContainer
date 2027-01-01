package org.artifactory.dapr;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A real self-hosted daprd (no Docker, no placement or scheduler) for the *IT tests, with local components only:
 * state.sqlite ({@code statestore}), bindings.localstorage ({@code blobs}), pubsub.in-memory ({@code pubsub}) and
 * secretstores.local.file ({@code secretstore}), the repository's own {@code components/local} set with the paths
 * pointed into a temp directory, plus {@code components/redis} on request. The binary comes
 * from the {@code daprd.path} system property; without it the test fails (it is never skipped).
 */
public final class Daprd implements AutoCloseable {

    private final Process process;
    private final Path dir;
    private final Path log;
    private final int httpPort;

    private Daprd(Process process, Path dir, Path log, int httpPort) {
        this.process = process;
        this.dir = dir;
        this.log = log;
        this.httpPort = httpPort;
    }

    /**
     * Starts daprd and waits until its components are up.
     *
     * @param appPort the port of the test's application (subscriptions), or 0 for none
     */
    public static Daprd start(int appPort) throws IOException, InterruptedException {
        return start(appPort, "{}", 0);
    }

    /**
     * Starts daprd with {@code secretsJson} as the local secret store's file ({@code secretstore}) and, when
     * {@code redisPort} is positive, {@code components/redis} (the {@code configstore} configuration store) pointed
     * at a Redis on that port.
     */
    public static Daprd start(int appPort, String secretsJson, int redisPort)
            throws IOException, InterruptedException {
        String binary = System.getProperty("daprd.path", "");
        if (binary.isBlank() || !Files.isExecutable(Path.of(binary))) {
            throw new IllegalStateException("daprd.path must name the daprd binary (got '" + binary
                    + "'); run with -Pdapr-it -Ddaprd.path=/path/to/daprd");
        }
        Path dir = Files.createTempDirectory("daprd-it");
        Path resources = Files.createDirectories(dir.resolve("components"));
        Files.createDirectories(dir.resolve("blobs"));
        Files.writeString(dir.resolve("secrets.json"), secretsJson, StandardCharsets.UTF_8);
        copyComponents(componentsDir(), resources, dir, 0);
        if (redisPort > 0) {
            copyComponents(componentsDir().resolveSibling("redis"), resources, dir, redisPort);
        }
        int http = freePort();
        List<String> command = new ArrayList<>(List.of(binary, "--app-id", "containercontainer-it",
                "--mode", "standalone", "--resources-path", resources.toString(),
                "--dapr-http-port", Integer.toString(http), "--dapr-grpc-port", Integer.toString(freePort()),
                "--dapr-internal-grpc-port", Integer.toString(freePort()), "--metrics-port",
                Integer.toString(freePort()), "--enable-metrics=false", "--log-level", "info"));
        if (appPort > 0) {
            command.addAll(List.of("--app-port", Integer.toString(appPort), "--app-protocol", "http"));
        }
        Path log = dir.resolve("daprd.log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        Daprd daprd = new Daprd(process, dir, log, http);
        daprd.awaitHealthy(Duration.ofSeconds(30));
        return daprd;
    }

    public URI endpoint() {
        return URI.create("http://127.0.0.1:" + httpPort);
    }

    /** The directory bindings.localstorage writes to. */
    public Path blobsDir() {
        return dir.resolve("blobs");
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

    private void awaitHealthy(Duration timeout) throws IOException, InterruptedException {
        HttpDaprClient client = new HttpDaprClient(endpoint(), null, Duration.ofSeconds(2));
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("daprd exited with " + process.exitValue() + ":\n" + log());
            }
            if (client.isHealthy()) {
                return;
            }
            Thread.sleep(100);
        }
        close();
        throw new IllegalStateException("daprd not healthy after " + timeout + ":\n" + log());
    }

    private static void copyComponents(Path from, Path to, Path dataDir, int redisPort) throws IOException {
        try (var files = Files.list(from)) {
            for (Path component : files.filter(p -> p.toString().endsWith(".yaml")).toList()) {
                String yaml = Files.readString(component, StandardCharsets.UTF_8)
                        .replace("/var/opt/jfrog/artifactory/data/dapr", dataDir.toString())
                        .replace("127.0.0.1:6379", "127.0.0.1:" + redisPort);
                Files.writeString(to.resolve(component.getFileName()), yaml, StandardCharsets.UTF_8);
            }
        }
    }

    /** The repository's components/local directory (the module runs two levels below the repository root). */
    static Path componentsDir() {
        Path here = Path.of("").toAbsolutePath();
        for (Path p = here; p != null; p = p.getParent()) {
            Path candidate = p.resolve("components/local");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("components/local not found above " + here);
    }

    public static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
