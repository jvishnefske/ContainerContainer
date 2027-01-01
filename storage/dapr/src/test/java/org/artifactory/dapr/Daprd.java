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
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A real self-hosted daprd (no Docker, no placement or scheduler) for the *IT tests, with local components only:
 * state.sqlite ({@code statestore}), bindings.localstorage ({@code blobs}) and pubsub.in-memory ({@code pubsub}), the
 * repository's own {@code components/local} set with the paths pointed into a temp directory. The binary comes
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
        return start(appPort, null);
    }

    /**
     * Starts daprd connected to a Dapr scheduler (the jobs API) and waits until its components are up.
     *
     * @param appPort   the port of the test's application (subscriptions, job triggers), or 0 for none
     * @param scheduler the scheduler's {@code host:port}, or null for none
     */
    public static Daprd start(int appPort, String scheduler) throws IOException, InterruptedException {
        return start("local", Map.of(), appPort, scheduler);
    }

    /**
     * Starts daprd with the repository's {@code components/<set>} definitions, every {@code replacements} key
     * replaced by its value (and the local data path pointed into a temp directory).
     */
    public static Daprd start(String set, Map<String, String> replacements, int appPort, String scheduler)
            throws IOException, InterruptedException {
        String binary = requiredBinary("daprd.path", "daprd");
        Path dir = Files.createTempDirectory("daprd-it");
        Path resources = Files.createDirectories(dir.resolve("components"));
        Files.createDirectories(dir.resolve("blobs"));
        try (var files = Files.list(componentsDir().resolveSibling(set))) {
            for (Path component : files.filter(p -> p.toString().endsWith(".yaml")).toList()) {
                String yaml = Files.readString(component, StandardCharsets.UTF_8)
                        .replace("/var/opt/jfrog/artifactory/data/dapr", dir.toString());
                for (Map.Entry<String, String> r : replacements.entrySet()) {
                    yaml = yaml.replace(r.getKey(), r.getValue());
                }
                Files.writeString(resources.resolve(component.getFileName()), yaml, StandardCharsets.UTF_8);
            }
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
        if (scheduler != null) {
            command.addAll(List.of("--scheduler-host-address", scheduler));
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

    /** The executable a system property names; the test fails (never skips) without it. */
    public static String requiredBinary(String property, String what) {
        String binary = System.getProperty(property, "");
        if (binary.isBlank() || !Files.isExecutable(Path.of(binary))) {
            throw new IllegalStateException(property + " must name the " + what + " binary (got '" + binary
                    + "'); run with -Pdapr-it -D" + property + "=/path/to/" + what);
        }
        return binary;
    }

    public static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
