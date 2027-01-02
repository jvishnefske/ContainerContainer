package org.artifactory.ui.rest.resource;

import org.artifactory.rest.common.resource.BaseResource;
import org.artifactory.rest.common.service.ArtifactoryRestResponse;
import org.artifactory.rest.common.service.RestResponse;
import org.artifactory.rest.common.service.StreamRestResponse;
import org.artifactory.ui.rest.resource.admin.advanced.support.UserSupportResource;
import org.artifactory.ui.rest.resource.admin.configuration.generalconfiguration.GeneralConfigurationResource;
import org.artifactory.ui.rest.resource.admin.configuration.licenses.LicenseExportResource;
import org.artifactory.ui.rest.resource.admin.monitoring.systemlogs.SystemLogsResource;
import org.artifactory.ui.rest.resource.artifacts.browse.treebrowser.actions.ArtifactActionsResource;
import org.artifactory.ui.rest.resource.artifacts.browse.treebrowser.tabs.views.ViewsResource;
import org.artifactory.ui.rest.resource.artifacts.setmeup.SetMeUpResource;
import org.artifactory.ui.rest.resource.general.GeneralScreenResource;
import org.artifactory.ui.rest.resource.subscriptions.SubscriptionsResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.DependencyDescriptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.MethodParameter;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.core.type.filter.TypeFilter;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Two {@link RestResponse} beans exist, {@code artifactoryUiResponse} ({@link ArtifactoryRestResponse}) and
 * {@code streamingRestResponse} ({@link StreamRestResponse}, a subclass of it). {@link BaseResource} injects the
 * former; the resources that stream files override its setter to inject the latter. These tests resolve each
 * setter's parameter the way {@code @Autowired} method injection does.
 */
class StreamingRestResponseInjectionTest {

    private DefaultListableBeanFactory beanFactory;

    @BeforeEach
    void scanRestResponses() {
        beanFactory = new DefaultListableBeanFactory();
        ClassPathBeanDefinitionScanner scanner = new ClassPathBeanDefinitionScanner(beanFactory);
        TypeFilter restResponses = new AssignableTypeFilter(RestResponse.class);
        scanner.addExcludeFilter((reader, factory) -> !restResponses.match(reader, factory));
        scanner.scan(RestResponse.class.getPackageName());
    }

    @Test
    void bothResponsesAreBeans() {
        assertEquals(Set.of("artifactoryUiResponse", "streamingRestResponse"),
                Set.of(beanFactory.getBeanNamesForType(RestResponse.class)));
    }

    @Test
    void theBaseResourceSetterInjectsTheUiResponse() throws NoSuchMethodException {
        assertEquals(ArtifactoryRestResponse.class, injectedResponse(BaseResource.class).getClass());
    }

    @ParameterizedTest
    @ValueSource(classes = {ArtifactActionsResource.class, GeneralConfigurationResource.class,
            GeneralScreenResource.class, LicenseExportResource.class, SetMeUpResource.class,
            SubscriptionsResource.class, SystemLogsResource.class, UserSupportResource.class, ViewsResource.class})
    void aStreamingResourceSetterInjectsTheStreamingResponse(Class<?> resource) throws NoSuchMethodException {
        assertEquals(StreamRestResponse.class, injectedResponse(resource).getClass());
    }

    private Object injectedResponse(Class<?> resource) throws NoSuchMethodException {
        MethodParameter parameter = new MethodParameter(
                resource.getMethod("setArtifactoryResponse", RestResponse.class), 0);
        DependencyDescriptor descriptor = new DependencyDescriptor(parameter, true);
        descriptor.setContainingClass(resource);
        return beanFactory.resolveDependency(descriptor, "resource");
    }
}
