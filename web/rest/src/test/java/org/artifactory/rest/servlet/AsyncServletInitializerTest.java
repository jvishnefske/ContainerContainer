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

import org.junit.jupiter.api.Test;

import jakarta.servlet.ServletException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Tests {@link AsyncServletInitializer}.
 */
class AsyncServletInitializerTest {

    @Test
    void successfulInitializationReleasesTheWaiterWithoutFailure() {
        AsyncServletInitializer initializer = new AsyncServletInitializer();
        AtomicInteger runs = new AtomicInteger();
        initializer.start(Runnable::run, runs::incrementAndGet);
        assertTimeoutPreemptively(Duration.ofSeconds(10), initializer::awaitCompletion);
        assertEquals(1, runs.get());
        assertNull(initializer.takeFailure());
    }

    @Test
    void failedInitializationIsReportedOnce() {
        AsyncServletInitializer initializer = new AsyncServletInitializer();
        initializer.start(Runnable::run, () -> {
            throw new ServletException("boom");
        });
        assertTimeoutPreemptively(Duration.ofSeconds(10), initializer::awaitCompletion);
        assertInstanceOf(ServletException.class, initializer.takeFailure());
        assertNull(initializer.takeFailure());
    }

    @Test
    void missingClassIsReportedAsFailure() {
        AsyncServletInitializer initializer = new AsyncServletInitializer();
        initializer.runNow(() -> {
            throw new NoClassDefFoundError("org/example/Missing");
        });
        assertInstanceOf(NoClassDefFoundError.class, initializer.takeFailure());
    }
}
