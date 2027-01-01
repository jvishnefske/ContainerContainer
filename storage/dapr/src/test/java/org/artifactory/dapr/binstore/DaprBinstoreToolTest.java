package org.artifactory.dapr.binstore;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.FakeDaprdServer;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.InMemoryDaprClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.artifactory.dapr.binstore.DaprBinaryProviderTest.random;
import static org.assertj.core.api.Assertions.assertThat;

/** The operator tool: filestore copy and parity check, sweep and usage, against a fake daprd over HTTP. */
class DaprBinstoreToolTest {

    @TempDir
    Path tmp;

    private InMemoryDaprClient backend;
    private FakeDaprdServer daprd;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    @BeforeEach
    void start() throws IOException {
        backend = new InMemoryDaprClient();
        daprd = new FakeDaprdServer(backend);
    }

    @AfterEach
    void stop() {
        daprd.close();
    }

    @Test
    void copyMovesAFilestoreIntoDaprAndVerifyProvesParity() throws Exception {
        Path filestore = tmp.resolve("filestore");
        List<byte[]> contents = new ArrayList<>();
        for (int size : new int[] {0, 1, 100, 3 * 1024 + 7}) {
            contents.add(file(filestore, random(size)));
        }
        Files.createDirectories(filestore.resolve("_pre"));
        Files.writeString(filestore.resolve("_pre/" + "c".repeat(40)), "temp");
        Files.writeString(filestore.resolve("README"), "not a binary");

        assertThat(run("copy", "--filestore", filestore.toString(), "--chunk-size", "1024", "--threads", "2"))
                .isZero();
        assertThat(lastLine()).isEqualTo("copy: 4 files, 4 copied (3180 bytes), 0 already present, 0 problems");
        assertThat(backend.bindingObjects("blobs")).hasSize(0 + 1 + 1 + 4);

        assertThat(run("copy", "--filestore", filestore.toString())).isZero();
        assertThat(lastLine()).isEqualTo("copy: 4 files, 0 copied (0 bytes), 4 already present, 0 problems");

        assertThat(run("verify", "--filestore", filestore.toString(), "--content")).isZero();
        assertThat(lastLine()).isEqualTo("verify: 4 files, 4 ok (content checked), 0 problems");

        assertThat(run("usage")).isZero();
        assertThat(lastLine()).isEqualTo("usage: 3180 bytes in 4 binaries");
    }

    @Test
    void copyAndVerifyReportCorruptMissingAndMismatchedBinaries() throws Exception {
        Path filestore = tmp.resolve("filestore");
        file(filestore, random(10));
        String wrong = "d".repeat(40);
        Files.createDirectories(filestore.resolve("dd"));
        Files.write(filestore.resolve("dd/" + wrong), random(11));

        assertThat(run("copy", "--filestore", filestore.toString())).isEqualTo(1);
        assertThat(text()).contains("corrupt " + filestore.resolve("dd/" + wrong) + ": content SHA-1 is ");
        assertThat(lastLine()).isEqualTo("copy: 2 files, 1 copied (10 bytes), 0 already present, 1 problems");

        assertThat(run("verify", "--filestore", filestore.toString())).isEqualTo(1);
        assertThat(text()).contains("missing " + wrong);

        // the same SHA-1 stored with another length, then content that does not match its name
        byte[] other = random(12);
        String sha1 = TestBinaryStream.sha1Of(other);
        new DaprBlobStore(backend, DaprBlobStore.Settings.defaults()).put(
                new java.io.ByteArrayInputStream(other), () -> new DaprBlobStore.Checksums(wrong, null, null));
        assertThat(run("verify", "--filestore", filestore.toString(), "--content")).isEqualTo(1);
        assertThat(text()).contains("length mismatch " + wrong + ": 11 bytes on disk, 12 in Dapr");
        assertThat(run("copy", "--filestore", filestore.toString())).isEqualTo(1);
        assertThat(text()).contains("length mismatch " + filestore.resolve("dd/" + wrong));

        Files.write(filestore.resolve("dd/" + wrong), random(12));
        assertThat(run("verify", "--filestore", filestore.toString(), "--content")).isEqualTo(1);
        assertThat(text()).contains("content mismatch " + wrong + ": Dapr content has SHA-1 " + sha1);
    }

    @Test
    void sweepAndDryRunReportWhatTheyFound() throws Exception {
        assertThat(run("sweep", "--dry-run")).isZero();
        assertThat(lastLine()).isEqualTo("sweep (dry run): 0 uploads, 0 live, 0 in progress, 0 unowned, 0 orphaned,"
                + " 0 chunks deleted, 0 failures");

        String upload = "11111111-2222-3333-4444-555555555555";
        backend.saveState("statestore", "upload-" + upload, "{\"v\":1,\"started\":0}");
        backend.invokeBinding("blobs", "create", new byte[] {1}, Map.of("fileName", upload + ".0"));
        assertThat(run("sweep", "--grace-hours", "1")).isZero();
        assertThat(lastLine()).isEqualTo("sweep: 1 uploads, 0 live, 0 in progress, 0 unowned, 1 orphaned,"
                + " 1 chunks deleted, 0 failures");
        assertThat(backend.bindingObjects("blobs")).isEmpty();
    }

    @Test
    void sweepFailuresGiveExitStatusOne() {
        FaultyDaprClient faulty = new FaultyDaprClient(backend);
        faulty.failDeleteChunks = true;
        String upload = "11111111-2222-3333-4444-555555555555";
        backend.saveState("statestore", "upload-" + upload, "{\"v\":1,\"started\":0}");
        backend.invokeBinding("blobs", "create", new byte[] {1}, Map.of("fileName", upload + ".0"));

        assertThat(new DaprBinstoreTool(new PrintStream(output, true, StandardCharsets.UTF_8), o -> faulty)
                .run(new String[] {"sweep"})).isEqualTo(1);
        assertThat(lastLine()).endsWith("0 chunks deleted, 1 failures");
    }

    @Test
    void usageErrorsExitWithTwoAndSidecarErrorsWithOne() throws Exception {
        assertThat(run()).isEqualTo(2);
        assertThat(text()).contains("error: no command").contains("usage: DaprBinstoreTool");
        assertThat(run("copy", "stray")).isEqualTo(2);
        assertThat(text()).contains("unexpected argument 'stray'");
        assertThat(run("copy", "--filestore")).isEqualTo(2);
        assertThat(text()).contains("option --filestore needs a value");
        assertThat(run("nope")).isEqualTo(2);
        assertThat(text()).contains("unknown command 'nope'");
        assertThat(run("usage", "--chunk-size", "x")).isEqualTo(2);
        assertThat(run("copy")).isEqualTo(1);
        assertThat(text()).contains("--filestore DIR is required");
        assertThat(run("verify", "--filestore", tmp.resolve("absent").toString())).isEqualTo(1);
        assertThat(text()).contains("is not a directory");
        Files.createDirectories(tmp.resolve("empty"));
        assertThat(run("copy", "--filestore", tmp.resolve("empty").toString(), "--threads", "0")).isEqualTo(1);
        assertThat(text()).contains("--threads must be positive");

        backend.setHealthy(false);
        daprd.close();
        assertThat(run("usage")).isEqualTo(1);
        assertThat(text()).contains("error: Could not read the usage record");
        Path filestore = tmp.resolve("filestore");
        file(filestore, random(3));
        assertThat(run("copy", "--filestore", filestore.toString())).isEqualTo(1);
        assertThat(text()).contains("failed " + filestore);
    }

    @Test
    void optionsMapToTheProviderParameters() {
        DaprBinstoreTool.Options o = DaprBinstoreTool.Options.parse(new String[] {"sweep", "--state-store", "meta",
                "--binding", "s3", "--key-metadata", "key", "--key-prefix", "cc/", "--create-metadata",
                "decodeBase64=true", "--chunk-size", "2048", "--dry-run"});
        DaprBlobStore.Settings s = DaprBinstoreTool.settings(o);
        assertThat(s).isEqualTo(new DaprBlobStore.Settings("meta", "s3", 2048, "key", "cc/",
                Map.of("decodeBase64", "true"), true));
        assertThat(o.flag("--dry-run")).isTrue();
        assertThat(o.get("--binding", "x")).isEqualTo("s3");
        assertThat(o.get("--absent", "x")).isEqualTo("x");
    }

    private int run(String... args) {
        output.reset();
        Function<DaprBinstoreTool.Options, DaprClient> clients = o -> new HttpDaprClient(daprd.endpoint(), null,
                Duration.ofSeconds(5));
        return new DaprBinstoreTool(new PrintStream(output, true, StandardCharsets.UTF_8), clients).run(args);
    }

    private String text() {
        return output.toString(StandardCharsets.UTF_8);
    }

    private String lastLine() {
        String[] lines = text().strip().split("\n");
        return lines[lines.length - 1];
    }

    private static byte[] file(Path filestore, byte[] content) throws Exception {
        String sha1 = TestBinaryStream.sha1Of(content);
        Path dir = Files.createDirectories(filestore.resolve(sha1.substring(0, 2)));
        Files.write(dir.resolve(sha1), content);
        return content;
    }
}
