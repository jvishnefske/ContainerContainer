package org.artifactory.dapr;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A throwaway redis-server for the *IT tests (no persistence, loopback, free port), with a minimal RESP client for
 * {@code SET} and {@code DEL}. The binary comes from the {@code redis.path} system property; without it the test
 * fails (it is never skipped).
 */
public final class RedisServer implements AutoCloseable {

    private final Process process;
    private final int port;

    private RedisServer(Process process, int port) {
        this.process = process;
        this.port = port;
    }

    public static RedisServer start() throws IOException, InterruptedException {
        String binary = System.getProperty("redis.path", "");
        if (binary.isBlank() || !Files.isExecutable(Path.of(binary))) {
            throw new IllegalStateException("redis.path must name the redis-server binary (got '" + binary
                    + "'); run with -Pdapr-it -Dredis.path=/path/to/redis-server");
        }
        int port = Daprd.freePort();
        Process process = new ProcessBuilder(List.of(binary, "--port", Integer.toString(port), "--bind",
                "127.0.0.1", "--save", "", "--appendonly", "no")).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        RedisServer redis = new RedisServer(process, port);
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (true) {
            try {
                redis.command("PING");
                return redis;
            } catch (IOException e) {
                if (System.nanoTime() > deadline || !process.isAlive()) {
                    redis.close();
                    throw new IllegalStateException("redis-server did not start on port " + port, e);
                }
                Thread.sleep(50);
            }
        }
    }

    public int port() {
        return port;
    }

    public void set(String key, String value) throws IOException {
        command("SET", key, value);
    }

    public void del(String key) throws IOException {
        command("DEL", key);
    }

    /** Sends one command and returns the first line of the reply. */
    String command(String... args) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            StringBuilder request = new StringBuilder("*").append(args.length).append("\r\n");
            for (String arg : args) {
                byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
                request.append('$').append(bytes.length).append("\r\n").append(arg).append("\r\n");
            }
            OutputStream out = socket.getOutputStream();
            out.write(request.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            StringBuilder line = new StringBuilder();
            int c;
            while ((c = in.read()) != -1 && c != '\n') {
                line.append((char) c);
            }
            String reply = line.toString().trim();
            if (reply.startsWith("-")) {
                throw new IOException("redis: " + reply);
            }
            return reply;
        }
    }

    @Override
    public void close() throws InterruptedException {
        process.destroy();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }
}
