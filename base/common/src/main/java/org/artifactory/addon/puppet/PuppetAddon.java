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

package org.artifactory.addon.puppet;

import org.artifactory.common.addon.Addon;
import org.artifactory.fs.FileInfo;
import org.artifactory.repo.RepoPath;

import jakarta.annotation.Nullable;

/**
 * @author jainishshah
 */
public interface PuppetAddon extends Addon {

    default void addPuppetPackage(FileInfo repoPath) {

    }

    default void removePuppetPackage(FileInfo fileInfo) {

    }

    default void reindexPuppetRepo(String repoKey) {
    }

    /**
     * @return the Puppet metadata of the module at the given path, or null when it is not available
     */
    @Nullable
    default PuppetInfo getPuppetInfo(RepoPath repoPath) {
        return null;
    }

    default boolean isPuppetFile(RepoPath repoPath) {
        return false;
    }
}
