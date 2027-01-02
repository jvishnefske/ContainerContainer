package org.artifactory.api.security;

import org.artifactory.security.UserInfo;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link AuthenticatedUsers}.
 */
class AuthenticatedUsersTest {

    @Test
    void returnsTheCurrentUser() {
        UserGroupService userGroupService = mock(UserGroupService.class);
        UserInfo user = mock(UserInfo.class);
        when(userGroupService.currentUser()).thenReturn(user);
        assertSame(user, AuthenticatedUsers.require(userGroupService));
    }

    @Test
    void refusesWhenNobodyIsAuthenticated() {
        UserGroupService userGroupService = mock(UserGroupService.class);
        assertThrows(AuthorizationException.class, () -> AuthenticatedUsers.require(userGroupService));
    }
}
