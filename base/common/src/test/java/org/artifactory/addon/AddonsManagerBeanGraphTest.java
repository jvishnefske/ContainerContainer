package org.artifactory.addon;

import org.artifactory.addon.ha.HaWorkQueueInfoConfig;
import org.artifactory.spring.Reloadable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.DependencyDescriptor;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotationBeanNameGenerator;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.MethodParameter;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.core.type.filter.TypeFilter;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Component scanning (as in {@code applicationContext.xml}) finds exactly one {@link AddonsManager} in the add-on
 * package, {@link OssAddonsManager}; the abstract {@link AddonsManagerBase} is never a bean. So every
 * {@code AddonsManager} injection point receives {@code ossAddonsManager}.
 */
class AddonsManagerBeanGraphTest {

    private static final String ADDON_PACKAGE = "org.artifactory.addon";

    @Test
    void componentScanningFindsOnlyTheOssAddonsManager() {
        assertThat(scannedAddonsManagers())
                .extracting(BeanDefinition::getBeanClassName)
                .containsExactly(OssAddonsManager.class.getName());
    }

    @Test
    void anAddonsManagerInjectionPointReceivesTheOssAddonsManager() throws NoSuchMethodException {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        AnnotationConfigUtils.registerAnnotationConfigProcessors(beanFactory);
        for (BeanDefinition definition : scannedAddonsManagers()) {
            ((AbstractBeanDefinition) definition).setInstanceSupplier(() -> mock(OssAddonsManager.class));
            beanFactory.registerBeanDefinition(
                    AnnotationBeanNameGenerator.INSTANCE.generateBeanName(definition, beanFactory), definition);
        }
        MethodParameter injectionPoint = new MethodParameter(
                HaWorkQueueInfoConfig.class.getMethod("haEventsWorkQueueInfo", AddonsManager.class), 0);

        assertThat(beanFactory.getBeanNamesForType(AddonsManager.class)).containsExactly("ossAddonsManager");
        DependencyDescriptor descriptor = new DependencyDescriptor(injectionPoint, true);
        assertThat(beanFactory.resolveDependency(descriptor, "haWorkQueueInfoConfig"))
                .isInstanceOf(OssAddonsManager.class);
    }

    /** The add-on package's AddonsManagers that component scanning registers (filters as applicationContext.xml). */
    private static Set<BeanDefinition> scannedAddonsManagers() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(true);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Reloadable.class));
        TypeFilter addonsManagers = new AssignableTypeFilter(AddonsManager.class);
        scanner.addExcludeFilter((reader, factory) -> !addonsManagers.match(reader, factory));
        return scanner.findCandidateComponents(ADDON_PACKAGE);
    }
}
