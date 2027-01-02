package org.artifactory.storage.db.security.service;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Callable;

/**
 * Similar to {@link VersioningCacheImpl}, but loading the cache asynchronously after the first time.
 *
 * @author Shay Bagants
 * @author Gidi Shabat
 */
@Slf4j
public class AsyncVersioningCacheImpl<T extends BasicCacheModel> extends VersioningCacheImpl<T> {
    static final String BACKGROUND_THREAD_PREFIX = "async-versioning-cache-";

    private boolean active = true;
    /**
     * False once the background thread was interrupted and stopped; the cache then reloads synchronously.
     */
    private volatile boolean backgroundReloading = true;
    private final Object lock = new Object();

    public AsyncVersioningCacheImpl(long timeout, Callable<T> cacheLoader, long threadWaitingTime,
            long threadWaitingOnErrorMillis, String name) {
        super(timeout, cacheLoader, name);
        log.debug("[{}] Initializing async cache with background thread", name);
        Thread thread = new Thread(() -> doJob(threadWaitingTime, threadWaitingOnErrorMillis),
                BACKGROUND_THREAD_PREFIX + name);
        thread.start();
    }

    @Override
    public T get() {
        if (hasNewVersion()) {
            if (peekCache() != null && backgroundReloading) {
                synchronized (lock) {
                    try {
                        log.debug("[{}] Notifying background thread to reload cache", name);
                        lock.notifyAll();
                    } catch (Exception e) {
                        log.warn("[{}] Failed to notify background thread", name, e);
                    }
                }
            } else {
                log.debug("[{}] First load - using synchronous reload", name);
                super.get();
            }
        }
        return peekCache();
    }

    @Override
    public int promoteVersion() {
        synchronized (lock) {
            lock.notifyAll();
        }
        return super.promoteVersion();
    }

    @Override
    public void destroy() {
        active = false;
    }

    private void doJob(long waitOnLockMillis, long waitOnLockAfterErrorMillis) {
        while (active && backgroundReloading) {
            try {
                // first cache population is done synchronously
                if (peekCache() != null) {
                    while (hasNewVersion()) {
                        log.debug("[{}] Background thread reloading cache", name);
                        super.get();
                    }
                }
                lockAndWait(waitOnLockMillis);
            } catch (Exception e) {
                log.error("[{}] Error in background cache reload thread", name, e);
                lockAndWait(waitOnLockAfterErrorMillis);
            }
        }
    }

    private void lockAndWait(long maxMillisToWait) {
        synchronized (lock) {
            try {
                log.debug("[{}] Background thread waiting for {}ms", name, maxMillisToWait);
                lock.wait(maxMillisToWait);
            } catch (InterruptedException e) {
                log.warn("[{}] Background thread interrupted, the cache reloads synchronously from now on", name, e);
                backgroundReloading = false;
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("[{}] Background thread wait interrupted", name, e);
            }
        }
    }
}
