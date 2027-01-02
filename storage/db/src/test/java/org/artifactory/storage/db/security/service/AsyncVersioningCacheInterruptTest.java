package org.artifactory.storage.db.security.service;

import org.junit.jupiter.api.Test;

import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Tests that {@link AsyncVersioningCacheImpl} keeps serving fresh data after its background thread is interrupted.
 */
class AsyncVersioningCacheInterruptTest {

    private static final class Model implements BasicCacheModel {
        private long version;

        @Override
        public long getVersion() {
            return version;
        }

        @Override
        public void setVersion(long version) {
            this.version = version;
        }

        @Override
        public void destroy() {
            // nothing to release
        }
    }

    @Test
    void interruptedBackgroundThreadStopsAndGetReloadsSynchronously() throws InterruptedException {
        AtomicInteger loads = new AtomicInteger();
        Callable<Model> loader = () -> {
            loads.incrementAndGet();
            return new Model();
        };
        String name = "interrupt-test-" + System.nanoTime();
        AsyncVersioningCacheImpl<Model> cache = new AsyncVersioningCacheImpl<>(1000, loader, 60_000, 1, name);
        try {
            // the first load is synchronous
            assertNotNull(cache.get());
            assertEquals(1, loads.get());

            Thread background = findThread(AsyncVersioningCacheImpl.BACKGROUND_THREAD_PREFIX + name);
            background.interrupt();
            background.join(TimeUnit.SECONDS.toMillis(30));
            assertFalse(background.isAlive());

            cache.promoteVersion();
            Model reloaded = cache.get();
            assertEquals(2, loads.get());
            assertEquals(2, reloaded.getVersion());
        } finally {
            cache.destroy();
        }
    }

    private static Thread findThread(String threadName) {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> threadName.equals(thread.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No thread named " + threadName));
    }
}
