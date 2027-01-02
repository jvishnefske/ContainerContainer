package org.artifactory.rest.resource.search.types;

import jakarta.servlet.http.HttpServletRequest;
import org.artifactory.addon.rest.RestAddon;
import org.artifactory.api.repo.RepositoryService;
import org.artifactory.api.security.SecurityService;
import org.artifactory.rest.exception.RestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PatternSearchResourceTest {

    private final RestAddon restAddon = mock(RestAddon.class);
    private PatternSearchResource resource;

    @BeforeEach
    void setUp() {
        SecurityService securityService = mock(SecurityService.class);
        when(securityService.isAuthenticated()).thenReturn(true);
        resource = new PatternSearchResource(securityService, mock(RepositoryService.class), restAddon,
                mock(HttpServletRequest.class));
    }

    @Test
    void interruptedSearchFailsAndKeepsTheInterrupt() throws Exception {
        when(restAddon.searchArtifactsByPattern("repo:*")).thenThrow(new InterruptedException("stop"));

        RestException e = assertThrows(RestException.class, () -> resource.get("repo:*"));
        assertTrue(e.getMessage().contains("'repo:*'"));
        // Thread.interrupted() also clears the flag for the next test
        assertTrue(Thread.interrupted());
    }

    @Test
    void failedSearchFails() throws Exception {
        when(restAddon.searchArtifactsByPattern("repo:*"))
                .thenThrow(new ExecutionException(new IllegalStateException("broken")));

        RestException e = assertThrows(RestException.class, () -> resource.get("repo:*"));
        assertTrue(e.getMessage().contains("broken"));
        assertFalse(Thread.currentThread().isInterrupted());
    }
}
