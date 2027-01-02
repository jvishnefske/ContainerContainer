package org.artifactory.webapp.servlet;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Authentication cache keys hold the SHA-256 of the authorization header, never the header itself. */
class AccessFilterAuthCacheKeyTest {

    @Test
    void theHeaderIsKeptAsItsSha256() {
        AccessFilter.AuthCacheKey key = new AccessFilter.AuthCacheKey("abc", "127.0.0.1");

        assertThat(key.hashedHeader()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(key.hasEmptyHeader()).isFalse();
    }

    @Test
    void noHeaderIsTheEmptyHeader() {
        AccessFilter.AuthCacheKey none = new AccessFilter.AuthCacheKey(null, "127.0.0.1");

        assertThat(none.hasEmptyHeader()).isTrue();
        assertThat(none).isEqualTo(new AccessFilter.AuthCacheKey("", "127.0.0.1"));
        assertThat(none.hashedHeader())
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    @Test
    void keysDifferByHeaderAndAddress() {
        AccessFilter.AuthCacheKey key = new AccessFilter.AuthCacheKey("Authorization: Bearer a", "127.0.0.1");

        assertThat(key).isEqualTo(new AccessFilter.AuthCacheKey("Authorization: Bearer a", "127.0.0.1"))
                .hasSameHashCodeAs(new AccessFilter.AuthCacheKey("Authorization: Bearer a", "127.0.0.1"))
                .isNotEqualTo(new AccessFilter.AuthCacheKey("Authorization: Bearer b", "127.0.0.1"))
                .isNotEqualTo(new AccessFilter.AuthCacheKey("Authorization: Bearer a", "10.0.0.1"));
    }
}
