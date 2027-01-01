package spike;

import io.dapr.client.DaprClient;
import io.dapr.client.DaprClientBuilder;
import io.dapr.client.DaprPreviewClient;
import io.dapr.client.domain.State;
import io.dapr.client.domain.StateOptions;
import io.dapr.client.domain.TransactionalStateOperation;
import io.dapr.client.domain.UnlockResponseStatus;
import io.dapr.utils.TypeRef;
import reactor.core.Disposable;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Throwaway spike: each check prints PASS/FAIL with measured numbers; exit code = number of failures. */
public final class Spike {
    private static int failures;

    public static void main(String[] args) throws Exception {
        System.out.println("java.version=" + System.getProperty("java.version"));
        try (DaprClient client = new DaprClientBuilder().build();
             DaprPreviewClient preview = new DaprClientBuilder().buildPreviewClient()) {
            long t0 = System.nanoTime();
            client.waitForSidecar(10_000).block();
            report("sidecar ready", true, ms(t0) + " ms");
            state(client);
            pubsub(client, preview);
            binding(client);
            lock(preview);
        }
        System.out.println("FAILURES=" + failures);
        System.exit(failures);
    }

    private static void state(DaprClient c) {
        String store = "statestore";
        c.saveState(store, "k1", "v1").block();
        State<String> s1 = c.getState(store, "k1", String.class).block();
        report("state save/get", "v1".equals(s1.getValue()), "value=" + s1.getValue() + " etag=" + s1.getEtag());

        StateOptions fw = new StateOptions(StateOptions.Consistency.STRONG, StateOptions.Concurrency.FIRST_WRITE);
        c.saveState(store, "k1", s1.getEtag(), "v2", fw).block();
        boolean staleRejected;
        try {
            c.saveState(store, "k1", s1.getEtag(), "v3-stale", fw).block();
            staleRejected = false;
        } catch (Exception e) {
            staleRejected = true;
            System.out.println("    stale etag error: " + firstLine(e));
        }
        String now = c.getState(store, "k1", String.class).block().getValue();
        report("state etag optimistic concurrency", staleRejected && "v2".equals(now), "after stale write value=" + now);

        // Transaction: all-or-nothing, including when one op carries a stale etag.
        c.executeStateTransaction(store, List.of(
                new TransactionalStateOperation<>(TransactionalStateOperation.OperationType.UPSERT, new State<>("a", "A1", "")),
                new TransactionalStateOperation<>(TransactionalStateOperation.OperationType.UPSERT, new State<>("b", "B1", "")),
                new TransactionalStateOperation<>(TransactionalStateOperation.OperationType.DELETE, new State<>("k1"))))
                .block();
        String a = c.getState(store, "a", String.class).block().getValue();
        String k1 = c.getState(store, "k1", String.class).block().getValue();
        report("state transaction commit", "A1".equals(a) && k1 == null, "a=" + a + " k1=" + k1);

        State<String> sb = c.getState(store, "b", String.class).block();
        boolean txRejected;
        try {
            c.executeStateTransaction(store, List.of(
                    new TransactionalStateOperation<>(TransactionalStateOperation.OperationType.UPSERT, new State<>("a", "A2", "")),
                    new TransactionalStateOperation<>(TransactionalStateOperation.OperationType.UPSERT,
                            new State<>("b", "B2", "999999", fw)))).block();
            txRejected = false;
        } catch (Exception e) {
            txRejected = true;
            System.out.println("    tx stale etag error: " + firstLine(e));
        }
        String a2 = c.getState(store, "a", String.class).block().getValue();
        report("state transaction rollback on stale etag", txRejected && "A1".equals(a2),
                "a=" + a2 + " (b etag was " + sb.getEtag() + ")");

        long t = System.nanoTime();
        int n = 200;
        for (int i = 0; i < n; i++) {
            c.saveState(store, "bench-" + i, "x").block();
        }
        report("state save latency", true, String.format("%.2f ms/op over %d sequential saves", ms(t) / (double) n, n));
    }

    private static void pubsub(DaprClient c, DaprPreviewClient p) throws Exception {
        int n = 100;
        ConcurrentLinkedQueue<String> got = new ConcurrentLinkedQueue<>();
        CountDownLatch latch = new CountDownLatch(n);
        Disposable sub = p.subscribeToEvents("pubsub", "artifacts", new TypeRef<Map<String, Object>>() { })
                .subscribe(ev -> { got.add(String.valueOf(ev.get("seq"))); latch.countDown(); });
        Thread.sleep(1000); // streaming subscription registration
        long t = System.nanoTime();
        for (int i = 0; i < n; i++) {
            c.publishEvent("pubsub", "artifacts", Map.of("seq", i, "path", "libs-release/a/b/" + i + ".jar")).block();
        }
        boolean all = latch.await(15, TimeUnit.SECONDS);
        sub.dispose();
        report("pubsub publish/subscribe (streaming, no app port)", all && got.size() == n,
                "received " + got.size() + "/" + n + " in " + ms(t) + " ms");
    }

    private static void binding(DaprClient c) throws Exception {
        for (int size : new int[] {0, 1024, 1 << 20, 3 << 20, 8 << 20}) {
            byte[] data = new byte[size];
            new Random(size).nextBytes(data);
            String name = "sha-" + size;
            long t = System.nanoTime();
            try {
                c.invokeBinding("blobs", "create", data, Map.of("fileName", name)).block();
                byte[] back = c.invokeBinding("blobs", "get", new byte[0], Map.of("fileName", name)).block();
                boolean same = sha(data).equals(sha(back == null ? new byte[0] : back));
                report("binding put/get " + size + " B", same, "roundtrip " + ms(t) + " ms, returned "
                        + (back == null ? "null" : back.length) + " B");
            } catch (Exception e) {
                report("binding put/get " + size + " B", false, firstLine(e));
            }
        }
        c.invokeBinding("blobs", "delete", new byte[0], Map.of("fileName", "sha-1024")).block();
        boolean gone;
        try {
            c.invokeBinding("blobs", "get", new byte[0], Map.of("fileName", "sha-1024")).block();
            gone = false;
        } catch (Exception e) {
            gone = true;
            System.out.println("    get after delete: " + firstLine(e));
        }
        report("binding delete then get fails", gone, "");
    }

    private static void lock(DaprPreviewClient p) throws Exception {
        String store = "lockstore";
        boolean a = p.tryLock(store, "gc", "node-a", 30).block();
        boolean b = p.tryLock(store, "gc", "node-b", 30).block();
        UnlockResponseStatus wrong = p.unlock(store, "gc", "node-b").block();
        UnlockResponseStatus right = p.unlock(store, "gc", "node-a").block();
        boolean b2 = p.tryLock(store, "gc", "node-b", 30).block();
        p.unlock(store, "gc", "node-b").block();
        report("lock acquire/contend/release", a && !b && wrong == UnlockResponseStatus.LOCK_BELONG_TO_OTHERS
                        && right == UnlockResponseStatus.SUCCESS && b2,
                "a=" + a + " b=" + b + " unlock(b)=" + wrong + " unlock(a)=" + right + " b-after=" + b2);
        boolean x = p.tryLock(store, "ttl", "node-a", 2).block();
        Thread.sleep(3000);
        boolean y = p.tryLock(store, "ttl", "node-b", 2).block();
        report("lock expiry hands lock to another owner", x && y, "a=" + x + " b-after-3s=" + y);
    }

    private static void report(String name, boolean ok, String detail) {
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : " :: " + detail));
    }

    private static long ms(long t0) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
    }

    private static String firstLine(Exception e) {
        String m = String.valueOf(e.getMessage());
        int nl = m.indexOf('\n');
        return e.getClass().getSimpleName() + ": " + (nl < 0 ? m : m.substring(0, nl));
    }

    private static String sha(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }
}
