/*
 *
 * Artifactory is a binaries repository manager.
 * Copyright (C) 2018 JFrog Ltd.
 *
 * Artifactory is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 * Artifactory is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Artifactory.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.artifactory.rest.servlet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.ServletException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs a servlet's initialization on an application executor and lets the servlet wait for it. Keeps the
 * background work and its result out of the servlet instance, which the container shares between requests.
 */
final class AsyncServletInitializer {
    private static final Logger log = LoggerFactory.getLogger(AsyncServletInitializer.class);

    private final CountDownLatch done = new CountDownLatch(1);
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    /**
     * The initialization to run in the background.
     */
    @FunctionalInterface
    interface Initialization {
        void run() throws ServletException;
    }

    /**
     * Starts the initialization on the given executor.
     */
    void start(Executor executor, Initialization initialization) {
        executor.execute(() -> runNow(initialization));
    }

    /**
     * Runs the initialization in the calling thread, records any failure and releases the waiters.
     */
    void runNow(Initialization initialization) {
        try {
            initialization.run();
        } catch (Exception | NoClassDefFoundError e) {
            failure.set(e);
            log.error("Failed trying to start HttpServlet", e);
        } finally {
            done.countDown();
        }
    }

    /**
     * Waits until the initialization has finished, successfully or not.
     */
    void awaitCompletion() throws InterruptedException {
        done.await();
    }

    /**
     * @return the failure of the initialization, at most once; null if it succeeded or was already taken
     */
    Throwable takeFailure() {
        return failure.getAndSet(null);
    }
}
