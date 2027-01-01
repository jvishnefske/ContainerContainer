package org.artifactory.dapr;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The real backing services of the parity run, started as plain processes on loopback (no Docker): PostgreSQL
 * ({@code postgres.bin}: the directory holding {@code initdb}, {@code postgres} and {@code pg_isready}) and MinIO
 * ({@code minio.path}), each in its own temp directory with per-run random credentials. Missing binaries fail the
 * test. {@link #replacements()} fills the placeholders of {@code components/parity}.
 */
public final class ParityServices implements AutoCloseable {

    public static final String BUCKET = "containercontainer-parity";

    private final List<Process> processes = new ArrayList<>();
    private final Path dir;
    private final int pgPort;
    private final int s3Port;
    private final String accessKey;
    private final String secretKey;

    private ParityServices(Path dir, int pgPort, int s3Port, String accessKey, String secretKey) {
        this.dir = dir;
        this.pgPort = pgPort;
        this.s3Port = s3Port;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
    }

    public static ParityServices start() throws IOException, InterruptedException {
        Path pgBin = Path.of(System.getProperty("postgres.bin", ""));
        Daprd.requiredBinary("postgres.bin", "postgresql bin directory");
        String minio = Daprd.requiredBinary("minio.path", "minio");
        Path dir = Files.createTempDirectory("parity-it");
        SecureRandom random = new SecureRandom();
        ParityServices services = new ParityServices(dir, Daprd.freePort(), Daprd.freePort(),
                "it" + hex(random, 8), hex(random, 20));
        try {
            services.startPostgres(pgBin);
            services.startMinio(minio);
        } catch (IOException | InterruptedException | RuntimeException e) {
            services.close();
            throw e;
        }
        return services;
    }

    public Map<String, String> replacements() {
        return Map.of("@PG_PORT@", Integer.toString(pgPort), "@S3_ENDPOINT@", "http://127.0.0.1:" + s3Port,
                "@S3_BUCKET@", BUCKET, "@S3_ACCESS_KEY@", accessKey, "@S3_SECRET_KEY@", secretKey);
    }

    /** MinIO's data directory: one directory per bucket, one per object key (with xl.meta inside). */
    public Path bucketDir() {
        return dir.resolve("minio").resolve(BUCKET);
    }

    private void startPostgres(Path bin) throws IOException, InterruptedException {
        Path data = dir.resolve("pg");
        run(List.of(bin.resolve("initdb").toString(), "-D", data.toString(), "-U", "postgres", "--auth=trust",
                "--no-sync"), dir.resolve("initdb.log"));
        processes.add(new ProcessBuilder(bin.resolve("postgres").toString(), "-D", data.toString(), "-p",
                Integer.toString(pgPort), "-k", dir.toString(), "-c", "listen_addresses=127.0.0.1", "-c", "fsync=off")
                .redirectErrorStream(true).redirectOutput(dir.resolve("postgres.log").toFile()).start());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            Process ready = new ProcessBuilder(bin.resolve("pg_isready").toString(), "-h", "127.0.0.1", "-p",
                    Integer.toString(pgPort)).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (ready.waitFor() == 0) {
                return;
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("PostgreSQL not ready:\n" + Files.readString(dir.resolve("postgres.log")));
    }

    private void startMinio(String minio) throws IOException, InterruptedException {
        Files.createDirectories(bucketDir());
        ProcessBuilder builder = new ProcessBuilder(minio, "server", "--quiet", "--address", "127.0.0.1:" + s3Port,
                "--console-address", "127.0.0.1:" + Daprd.freePort(), dir.resolve("minio").toString())
                .redirectErrorStream(true).redirectOutput(dir.resolve("minio.log").toFile());
        builder.environment().put("MINIO_ROOT_USER", accessKey);
        builder.environment().put("MINIO_ROOT_PASSWORD", secretKey);
        builder.environment().put("MINIO_BROWSER", "off");
        processes.add(builder.start());
        HttpClient http = HttpClient.newHttpClient();
        URI ready = URI.create("http://127.0.0.1:" + s3Port + "/minio/health/ready");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            try {
                if (http.send(HttpRequest.newBuilder(ready).timeout(Duration.ofSeconds(2)).build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    return;
                }
            } catch (IOException e) {
                // not listening yet
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("MinIO not ready:\n" + Files.readString(dir.resolve("minio.log")));
    }

    private static void run(List<String> command, Path log) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (p.waitFor() != 0) {
            throw new IllegalStateException(String.join(" ", command) + " failed:\n" + Files.readString(log));
        }
    }

    private static String hex(SecureRandom random, int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    @Override
    public void close() throws InterruptedException {
        for (Process p : processes.reversed()) {
            p.destroy();
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
