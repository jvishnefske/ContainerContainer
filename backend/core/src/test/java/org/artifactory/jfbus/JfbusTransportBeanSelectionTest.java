package org.artifactory.jfbus;

import org.jfrog.eventing.facade.EventingFacade;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.DependencyDescriptor;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.ConfigurationClassPostProcessor;
import org.springframework.core.MethodParameter;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * {@code artifactory.jfbus.transport} selects the JFBus or the Dapr configurations; they exclude each other, so each
 * bean type below has one candidate per transport. These tests parse the configuration classes under the given
 * properties (bean definitions only: no bean is created except the mocks that stand in for the candidates) and
 * resolve the real injection points, to pin which bean each consumer gets.
 */
class JfbusTransportBeanSelectionTest {

    private static final Map<String, Object> JFBUS_TRANSPORT = Map.of(
            "artifactory.jfbus.working.mode", "ACTIVE",
            "artifactory.uemv2.publisher.enabled", "true");
    private static final Map<String, Object> DAPR_TRANSPORT = Map.of(
            "artifactory.jfbus.working.mode", "ACTIVE",
            "artifactory.jfbus.transport", "dapr",
            "artifactory.uemv2.publisher.enabled", "true");

    @Test
    void theJfbusTransportGivesTheUemV2PublisherTheJfbusFacade() throws NoSuchMethodException {
        DefaultListableBeanFactory beanFactory = parseUnder(JFBUS_TRANSPORT);

        assertThat(beanFactory.getBeanNamesForType(EventingFacade.class)).containsExactly("jfbusEventingClient");
        assertThat(beanFactory.getBeanDefinition("jfbusEventingClient").isPrimary()).isTrue();
        assertThat(resolve(beanFactory, uemV2EventPublisherFacade()))
                .isSameAs(beanFactory.getBean("jfbusEventingClient"));
    }

    /** UEM v2 keeps its own (JFBus) transport here, so a qualifier naming the JFBus facade would break this case. */
    @Test
    void theDaprTransportGivesTheUemV2PublisherTheDaprFacade() throws NoSuchMethodException {
        DefaultListableBeanFactory beanFactory = parseUnder(DAPR_TRANSPORT);

        assertThat(beanFactory.getBeanNamesForType(EventingFacade.class)).containsExactly("daprEventingFacade");
        assertThat(resolve(beanFactory, uemV2EventPublisherFacade()))
                .isSameAs(beanFactory.getBean("daprEventingFacade"));
    }

    @Test
    void theJfbusOutboxLifecycleListenerGetsTheJfbusLifecycleManager() throws NoSuchMethodException {
        DefaultListableBeanFactory beanFactory = parseUnder(JFBUS_TRANSPORT);
        Method listener = JfbusOutboxConfiguration.class.getMethod(
                "outboxPartitionLifecycleContextCreationListener", OutboxPartitionLifecycleManager.class);

        assertThat(beanFactory.getBeanNamesForType(OutboxPartitionLifecycleManager.class))
                .containsExactly("outboxPartitionLifecycleManager");
        assertThat(resolve(beanFactory, new MethodParameter(listener, 0)))
                .isSameAs(beanFactory.getBean("outboxPartitionLifecycleManager"));
    }

    @Test
    void theDaprOutboxLifecycleListenerGetsTheDaprLifecycleManager() throws NoSuchMethodException {
        DefaultListableBeanFactory beanFactory = parseUnder(DAPR_TRANSPORT);
        Method listener = DaprJfbusOutboxConfiguration.class.getDeclaredMethod(
                "daprOutboxPartitionLifecycleContextCreationListener", OutboxPartitionLifecycleManager.class);

        assertThat(beanFactory.getBeanNamesForType(OutboxPartitionLifecycleManager.class))
                .containsExactly("daprOutboxPartitionLifecycleManager");
        assertThat(resolve(beanFactory, new MethodParameter(listener, 0)))
                .isSameAs(beanFactory.getBean("daprOutboxPartitionLifecycleManager"));
    }

    private static MethodParameter uemV2EventPublisherFacade() throws NoSuchMethodException {
        return new MethodParameter(
                UemV2PublisherConfiguration.class.getMethod("uemV2EventPublisher", EventingFacade.class), 0);
    }

    private static DefaultListableBeanFactory parseUnder(Map<String, Object> properties) {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", new HashMap<>(properties)));
        new AnnotatedBeanDefinitionReader(beanFactory, environment).register(JfbusConfiguration.class,
                DaprJfbusConfiguration.class, JfbusOutboxConfiguration.class, DaprJfbusOutboxConfiguration.class,
                UemV2PublisherConfiguration.class);
        ConfigurationClassPostProcessor configurationParser = new ConfigurationClassPostProcessor();
        configurationParser.setEnvironment(environment);
        configurationParser.postProcessBeanDefinitionRegistry(beanFactory);
        mockEveryBeanOf(beanFactory, EventingFacade.class);
        mockEveryBeanOf(beanFactory, OutboxPartitionLifecycleManager.class);
        return beanFactory;
    }

    private static void mockEveryBeanOf(DefaultListableBeanFactory beanFactory, Class<?> type) {
        for (String name : beanFactory.getBeanNamesForType(type)) {
            ((AbstractBeanDefinition) beanFactory.getBeanDefinition(name)).setInstanceSupplier(() -> mock(type));
        }
    }

    private static Object resolve(DefaultListableBeanFactory beanFactory, MethodParameter injectionPoint) {
        return beanFactory.resolveDependency(new DependencyDescriptor(injectionPoint, true), "consumer");
    }
}
