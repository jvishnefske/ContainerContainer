package org.artifactory.security.access;

import org.artifactory.api.security.SecurityService;
import org.artifactory.storage.security.service.UserGroupStoreService;
import org.junit.jupiter.api.Test;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A remember-me login of a user who no longer exists is an invalid remember-me login, like that of a locked one. */
class AccessUserPassRememberMeTest {

    @Test
    void aRemovedUserCantReauthenticate() {
        UserGroupStoreService users = mock(UserGroupStoreService.class);
        when(users.findUser("gone")).thenReturn(null);
        AccessUserPassAuthenticationProvider provider = new AccessUserPassAuthenticationProvider(
                mock(AccessService.class), users, mock(SecurityService.class));

        assertThatThrownBy(() -> provider.reauthenticateRememberMe("gone"))
                .isInstanceOf(RememberMeAuthenticationException.class)
                .hasMessage("The user: 'gone' does not exist");
    }
}
