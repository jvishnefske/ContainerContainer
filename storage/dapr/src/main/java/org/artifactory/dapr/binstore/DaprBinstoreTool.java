package org.artifactory.dapr.binstore;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.HttpDaprClient;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Operator tool for the {@code dapr} binary provider, run next to a sidecar with the WAR's jars on the class path:
 * <pre>
 * java -cp 'WEB-INF/lib/*' org.artifactory.dapr.binstore.DaprBinstoreTool &lt;command&gt; [options]
 *
 *   copy   --filestore DIR           copy a file-system provider's filestore (DIR/&lt;xx&gt;/&lt;sha1&gt;) into Dapr;
 *                                    binaries already stored are skipped, so a rerun resumes
 *   verify --filestore DIR [--content]
 *                                    check that every filestore binary is stored in Dapr with the same length
 *                                    (and, with --content, the same SHA-1 when read back): the parity check
 *   sweep  [--grace-hours H] [--dry-run]
 *                                    remove orphan chunks of uploads older than H hours (24)
 *   usage                            print the usage record
 *
 * options: --dapr-endpoint URL (default DAPR_HTTP_ENDPOINT, else http://127.0.0.1:$DAPR_HTTP_PORT), --state-store,
 *          --binding, --key-metadata, --key-prefix, --create-metadata k=v,..., --chunk-size, --threads N (4),
 *          --timeout-seconds (30): the same names and defaults as the provider's binarystore.xml parameters
 * </pre>
 * Exit status: 0 when the command found no problem, 1 when it reported one, 2 on a usage error.
 */
public final class DaprBinstoreTool {

    private static final Pattern SHA1 = Pattern.compile("[0-9a-f]{40}");
    private static final List<String> FLAGS = List.of("--content", "--dry-run");

    private final PrintStream out;
    private final Function<Options, DaprClient> clients;

    DaprBinstoreTool(PrintStream out, Function<Options, DaprClient> clients) {
        this.out = out;
        this.clients = clients;
    }

    public static void main(String[] args) {
        Map<String, String> env = System.getenv();
        int status = new DaprBinstoreTool(System.out, o -> HttpDaprClient.fromEnvironment(env,
                o.get("--dapr-endpoint", ""), Duration.ofSeconds(Long.parseLong(o.get("--timeout-seconds", "30")))))
                .run(args);
        System.exit(status);
    }

    /** Parsed {@code --name value} options and bare flags. */
    record Options(String command, Map<String, String> values) {

        String get(String name, String defaultValue) {
            String value = values.get(name);
            return value == null || value.isBlank() ? defaultValue : value;
        }

        boolean flag(String name) {
            return values.containsKey(name);
        }

        static Options parse(String[] args) {
            if (args.length == 0) {
                throw new IllegalArgumentException("no command");
            }
            Map<String, String> values = new HashMap<>();
            for (int i = 1; i < args.length; i++) {
                String arg = args[i];
                if (!arg.startsWith("--")) {
                    throw new IllegalArgumentException("unexpected argument '" + arg + "'");
                }
                if (FLAGS.contains(arg)) {
                    values.put(arg, "true");
                } else if (i + 1 < args.length) {
                    values.put(arg, args[++i]);
                } else {
                    throw new IllegalArgumentException("option " + arg + " needs a value");
                }
            }
            return new Options(args[0], values);
        }
    }

    int run(String[] args) {
        Options options;
        DaprBlobStore store;
        try {
            options = Options.parse(args);
            store = new DaprBlobStore(clients.apply(options), settings(options));
        } catch (IllegalArgumentException e) {
            out.println("error: " + e.getMessage());
            out.println("usage: DaprBinstoreTool copy|verify --filestore DIR | sweep [--grace-hours H] [--dry-run]"
                    + " | usage  (see the class documentation for options)");
            return 2;
        }
        try {
            return switch (options.command()) {
                case "copy" -> copy(store, options);
                case "verify" -> verify(store, options);
                case "sweep" -> sweep(store, options);
                case "usage" -> {
                    DaprBlobStore.Usage usage = store.usage();
                    out.println("usage: " + usage.bytes() + " bytes in " + usage.binaries() + " binaries");
                    yield 0;
                }
                default -> {
                    out.println("error: unknown command '" + options.command() + "'");
                    yield 2;
                }
            };
        } catch (IOException | RuntimeException e) {
            out.println("error: " + e.getMessage());
            return 1;
        }
    }

    static DaprBlobStore.Settings settings(Options o) {
        return new DaprBlobStore.Settings(o.get("--state-store", "statestore"), o.get("--binding", "blobs"),
                Integer.parseInt(o.get("--chunk-size", Integer.toString(DaprBlobStore.DEFAULT_CHUNK_SIZE))),
                o.get("--key-metadata", "fileName"), o.get("--key-prefix", ""),
                DaprBinaryProvider.parseMetadata(o.get("--create-metadata", "")), true);
    }

    private int copy(DaprBlobStore store, Options options) throws IOException {
        AtomicLong copied = new AtomicLong();
        AtomicLong bytes = new AtomicLong();
        AtomicLong present = new AtomicLong();
        AtomicLong problems = new AtomicLong();
        List<Path> files = filestore(options);
        forEach(files, options, file -> {
            String sha1 = file.getFileName().toString();
            long size = Files.size(file);
            Optional<BlobManifest> existing = store.manifest(sha1);
            if (existing.isPresent()) {
                if (existing.get().length() == size) {
                    present.incrementAndGet();
                } else {
                    problem(problems, "length mismatch " + file + ": " + size + " bytes on disk, "
                            + existing.get().length() + " in Dapr");
                }
                return;
            }
            DaprBlobStore.Checksums sums = checksums(file);
            if (!sums.sha1().equals(sha1)) {
                problem(problems, "corrupt " + file + ": content SHA-1 is " + sums.sha1() + "; not copied");
                return;
            }
            try (InputStream in = Files.newInputStream(file)) {
                store.put(in, () -> sums);
            }
            copied.incrementAndGet();
            bytes.addAndGet(size);
        }, problems);
        out.println("copy: " + files.size() + " files, " + copied + " copied (" + bytes + " bytes), " + present
                + " already present, " + problems + " problems");
        return problems.get() == 0 ? 0 : 1;
    }

    private int verify(DaprBlobStore store, Options options) throws IOException {
        boolean content = options.flag("--content");
        AtomicLong ok = new AtomicLong();
        AtomicLong problems = new AtomicLong();
        List<Path> files = filestore(options);
        forEach(files, options, file -> {
            String sha1 = file.getFileName().toString();
            Optional<BlobManifest> manifest = store.manifest(sha1);
            if (manifest.isEmpty()) {
                problem(problems, "missing " + sha1 + " (" + file + ")");
                return;
            }
            long size = Files.size(file);
            if (manifest.get().length() != size) {
                problem(problems, "length mismatch " + sha1 + ": " + size + " bytes on disk, "
                        + manifest.get().length() + " in Dapr");
                return;
            }
            if (content) {
                MessageDigest digest = digest("SHA-1");
                try (InputStream in = new DigestInputStream(store.open(manifest.get(), 0, size), digest)) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
                String read = HexFormat.of().formatHex(digest.digest());
                if (!read.equals(sha1)) {
                    problem(problems, "content mismatch " + sha1 + ": Dapr content has SHA-1 " + read);
                    return;
                }
            }
            ok.incrementAndGet();
        }, problems);
        out.println("verify: " + files.size() + " files, " + ok + " ok" + (content ? " (content checked)" : "")
                + ", " + problems + " problems");
        return problems.get() == 0 ? 0 : 1;
    }

    private int sweep(DaprBlobStore store, Options options) {
        Duration grace = Duration.ofHours(Long.parseLong(options.get("--grace-hours",
                Long.toString(DaprBlobStore.DEFAULT_SWEEP_GRACE.toHours()))));
        DaprBlobStore.SweepReport r = store.sweep(grace, options.flag("--dry-run"));
        out.println("sweep" + (options.flag("--dry-run") ? " (dry run)" : "") + ": " + r.uploads() + " uploads, "
                + r.live() + " live, " + r.inProgress() + " in progress, " + r.unowned() + " unowned, "
                + r.orphaned() + " orphaned, " + r.chunksDeleted() + " chunks deleted, " + r.failures()
                + " failures");
        return r.failures() == 0 ? 0 : 1;
    }

    /** Every {@code <xx>/<sha1>} file of the filestore, skipping the provider's temp directories. */
    private static List<Path> filestore(Options options) throws IOException {
        String dir = options.get("--filestore", "");
        if (dir.isEmpty()) {
            throw new IllegalArgumentException("--filestore DIR is required");
        }
        Path root = Path.of(dir);
        if (!Files.isDirectory(root)) {
            throw new IOException("filestore " + root + " is not a directory");
        }
        try (Stream<Path> walk = Files.walk(root, 2)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> SHA1.matcher(p.getFileName().toString()).matches())
                    .filter(p -> p.getParent().getFileName().toString()
                            .equals(p.getFileName().toString().substring(0, 2)))
                    .sorted().toList();
        }
    }

    private interface FileTask {
        void run(Path file) throws IOException;
    }

    private void forEach(List<Path> files, Options options, FileTask task, AtomicLong problems) {
        int threads = Integer.parseInt(options.get("--threads", "4"));
        if (threads <= 0) {
            throw new IllegalArgumentException("--threads must be positive, got " + threads);
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> done = new ArrayList<>();
            for (Path file : files) {
                done.add(pool.submit(() -> {
                    try {
                        task.run(file);
                    } catch (IOException | RuntimeException e) {
                        problem(problems, "failed " + file + ": " + e.getMessage());
                    }
                }));
            }
            for (Future<?> f : done) {
                try {
                    f.get();
                } catch (Exception e) {
                    problem(problems, "failed: " + e.getMessage());
                }
            }
        }
    }

    private synchronized void problem(AtomicLong problems, String line) {
        problems.incrementAndGet();
        out.println(line);
    }

    static DaprBlobStore.Checksums checksums(Path file) throws IOException {
        MessageDigest sha1 = digest("SHA-1");
        MessageDigest sha2 = digest("SHA-256");
        MessageDigest md5 = digest("MD5");
        try (InputStream in = new DigestInputStream(new DigestInputStream(new DigestInputStream(
                Files.newInputStream(file), sha1), sha2), md5)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        HexFormat hex = HexFormat.of();
        return new DaprBlobStore.Checksums(hex.formatHex(sha1.digest()), hex.formatHex(sha2.digest()),
                hex.formatHex(md5.digest()));
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " is part of every JDK", e);
        }
    }
}
