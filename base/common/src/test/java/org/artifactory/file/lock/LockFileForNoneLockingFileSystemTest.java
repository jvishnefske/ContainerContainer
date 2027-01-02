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

package org.artifactory.file.lock;

import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests {@link LockFileForNoneLockingFileSystem}.
 */
@Test
public class LockFileForNoneLockingFileSystemTest {

    public void lockAndRelease() throws IOException {
        File dir = Files.createTempDirectory("lockfile").toFile();
        File file = new File(dir, "artifactory.lock");
        LockFileForNoneLockingFileSystem lockFile = new LockFileForNoneLockingFileSystem(file);
        assertSame(lockFile.tryLock(), lockFile);
        assertTrue(file.exists());
        assertTrue(lockFile.isLockedByMe());
        assertSame(lockFile.tryLock(), lockFile);
        lockFile.release();
        assertFalse(file.exists());
        assertFalse(lockFile.isLockedByMe());
        Files.delete(dir.toPath());
    }

    public void lockFailsWhenAnotherProcessCreatedTheFileFirst() {
        // exists() says no lock file, but createNewFile() finds one: another process won the race
        File racedFile = new File("raced.lock") {
            @Override
            public boolean exists() {
                return false;
            }

            @Override
            public boolean createNewFile() {
                return false;
            }
        };
        LockFileForNoneLockingFileSystem lockFile = new LockFileForNoneLockingFileSystem(racedFile);
        assertThrows(RuntimeException.class, lockFile::tryLock);
        assertFalse(lockFile.isLockedByMe());
    }

    public void releaseClearsTheLockEvenWhenTheFileCannotBeDeleted() {
        File undeletable = new File("undeletable.lock") {
            @Override
            public boolean exists() {
                return false;
            }

            @Override
            public boolean createNewFile() {
                return true;
            }

            @Override
            public boolean delete() {
                return false;
            }
        };
        LockFileForNoneLockingFileSystem lockFile = new LockFileForNoneLockingFileSystem(undeletable);
        lockFile.tryLock();
        assertTrue(lockFile.isLockedByMe());
        lockFile.release();
        assertFalse(lockFile.isLockedByMe());
    }
}
