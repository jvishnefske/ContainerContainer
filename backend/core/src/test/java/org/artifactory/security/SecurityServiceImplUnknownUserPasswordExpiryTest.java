package org.artifactory.security;

import com.google.common.cache.Cache;
import org.artifactory.security.exceptions.PasswordExpireException;
import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** (Un)expiring the password of a user remembered as unknown fails the same way as for a user not found. */
class SecurityServiceImplUnknownUserPasswordExpiryTest extends ArtifactoryHomeBoundJUnitTest {

    @Test
    void expiringTheCredentialsOfAnUnknownUserFails() {
        SecurityServiceImpl service = serviceRememberingUnknownUser("ghost");

        assertThatThrownBy(() -> service.expireUserCredentials("ghost"))
                .isInstanceOf(PasswordExpireException.class)
                .hasMessage("Expiring password has failed, User ghost does not exist");
    }

    @Test
    void unexpiringThePasswordOfAnUnknownUserFails() {
        SecurityServiceImpl service = serviceRememberingUnknownUser("ghost");

        assertThatThrownBy(() -> service.unexpirePassword("ghost"))
                .isInstanceOf(PasswordExpireException.class)
                .hasMessage("Expiring password has failed, User ghost does not exist");
    }

    /** A service that already saw a failed login of {@code userName}, a user it doesn't know. */
    private static SecurityServiceImpl serviceRememberingUnknownUser(String userName) {
        SecurityServiceImpl service = new SecurityServiceImpl();
        Cache<?, ?> unknownUsers = (Cache<?, ?>) ReflectionTestUtils.getField(service, "unknownUsersCache");
        List<Long> attempts = new ArrayList<>();
        attempts.add(System.currentTimeMillis());
        ReflectionTestUtils.invokeMethod(unknownUsers, "put", userName, attempts);
        return service;
    }
}
