package org.artifactory.ui.rest.service.artifacts.browse.treebrowser.tabs.puppet;

import org.artifactory.addon.AddonsManager;
import org.artifactory.addon.puppet.PuppetAddon;
import org.artifactory.api.repo.RepositoryService;
import org.artifactory.rest.common.service.ArtifactoryRestRequest;
import org.artifactory.rest.common.service.RestResponse;
import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.artifactory.ui.rest.model.artifacts.browse.treebrowser.tabs.puppet.PuppetArtifactInfoModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests {@link PuppetViewService} when no Puppet metadata is available for the module.
 */
class PuppetViewServiceTest extends ArtifactoryHomeBoundJUnitTest {

    @Mock
    private RepositoryService repositoryService;
    @Mock
    private AddonsManager addonsManager;
    @InjectMocks
    private PuppetViewService puppetViewService;

    private AutoCloseable mocks;

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    @Test
    void missingPuppetInfoLeavesTheResponseEmpty() {
        PuppetAddon puppetAddon = mock(PuppetAddon.class);
        when(addonsManager.addonByType(PuppetAddon.class)).thenReturn(puppetAddon);
        PuppetArtifactInfoModel model = new PuppetArtifactInfoModel();
        model.setRepoKey("puppet-local");
        model.setPath("acme/module-1.0.0.tar.gz");
        ArtifactoryRestRequest request = mock(ArtifactoryRestRequest.class);
        when(request.getImodel()).thenReturn(model);
        RestResponse response = mock(RestResponse.class);

        puppetViewService.execute(request, response);

        verify(response, never()).iModel(any());
        // the model keeps its repository data, nothing was filled in
        assertEquals("puppet-local", model.getRepoKey());
    }
}
