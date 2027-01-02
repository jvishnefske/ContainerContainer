package org.artifactory.security.ldap;

import org.springframework.security.authentication.BadCredentialsException;

/**
 * No LDAP search found the user. To the client it is the same failure as a wrong password, so a login attempt can't
 * tell which user names exist; Artifactory itself still knows, to drop the user's LDAP groups (RTFACT-15394).
 */
public class LdapUserNotFoundException extends BadCredentialsException {

    public LdapUserNotFoundException(String badCredentialsMessage) {
        super(badCredentialsMessage);
    }
}
