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

package org.artifactory.api.security;

import org.artifactory.security.UserInfo;

import jakarta.annotation.Nonnull;

/**
 * Access to the user of the current request for code that cannot work without one.
 */
public final class AuthenticatedUsers {

    private AuthenticatedUsers() {
    }

    /**
     * @param userGroupService the service that knows the current user
     * @return the authenticated user of the current thread
     * @throws AuthorizationException if nobody is authenticated in the current thread
     */
    @Nonnull
    public static UserInfo require(UserGroupService userGroupService) {
        UserInfo user = userGroupService.currentUser();
        if (user == null) {
            throw new AuthorizationException("This action requires an authenticated user");
        }
        return user;
    }
}
