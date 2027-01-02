package org.artifactory.security.access;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppliedPermissionsScopeTokenIdentityTest {

    @Test
    void identityTokenCarriesTheUserScope() {
        assertTrue(AppliedPermissionsScopeToken.isIdentityToken(
                List.of("applied-permissions/admin", AppliedPermissionsScopeToken.APPLIED_PERMISSIONS_USER)));
        assertFalse(AppliedPermissionsScopeToken.isIdentityToken(List.of("applied-permissions/admin")));
    }

    @Test
    void noScopeIsNoIdentityToken() {
        assertFalse(AppliedPermissionsScopeToken.isIdentityToken(null));
    }
}
