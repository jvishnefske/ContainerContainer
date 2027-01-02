package org.artifactory.spring;

import org.artifactory.probes.service.ProbesServiceImpl;
import org.artifactory.probes.tomcat.DisabledReadinessMonitor;
import org.artifactory.probes.tomcat.ServerReadinessMonitor;
import org.artifactory.probes.tomcat.TomcatReadinessMonitor;
import org.artifactory.repo.cleanup.EmptyFolderScanServiceImpl;
import org.artifactory.system.load.monitor.DisabledOutageSelfProbe;
import org.artifactory.system.load.monitor.OutageSelfProbe;
import org.artifactory.system.load.monitor.OutageSelfProbeImpl;
import org.artifactory.system.load.monitor.SystemLoadMonitorServiceDisabled;
import org.artifactory.system.load.monitor.SystemLoadMonitorServiceImpl;
import org.artifactory.system.load.monitor.SystemLoadProvider;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition;
import org.springframework.beans.factory.config.DependencyDescriptor;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.AnnotationBeanNameGenerator;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.core.MethodParameter;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;

/**
 * The monitors below come in pairs whose {@link ConditionalOnExpression} conditions exclude each other. These tests
 * register both classes of a pair the way component scanning does (conditions evaluated against the given
 * properties) and resolve the real injection point of their consumer, so they pin which implementation each
 * consumer gets. The {@code @Primary} on the real implementations only matters in a context that holds both classes
 * of a pair, which the last test builds directly.
 */
class ConditionalMonitorBeanSelectionTest {

    private static final String CONNECTORS_MONITOR = "artifactory.connectors.monitor.enabled";
    private static final String TOMCAT_MONITOR_MODE = "artifactory.tomcat.monitor.mode";
    private static final String SYSTEM_LOAD_MONITOR = "artifactory.system.load.monitor.enabled";
    private static final String OUTAGE_PROBE = "artifactory.system.load.outage.probe.enabled";

    record Pair(Class<?> dependencyType, Class<?> consumer, Class<?> primary, Class<?> fallback) {

        private static final Pair READINESS = new Pair(ServerReadinessMonitor.class, ProbesServiceImpl.class,
                TomcatReadinessMonitor.class, DisabledReadinessMonitor.class);
        private static final Pair SYSTEM_LOAD = new Pair(SystemLoadProvider.class, EmptyFolderScanServiceImpl.class,
                SystemLoadMonitorServiceImpl.class, SystemLoadMonitorServiceDisabled.class);
        private static final Pair OUTAGE_SELF_PROBE = new Pair(OutageSelfProbe.class,
                SystemLoadMonitorServiceImpl.class, OutageSelfProbeImpl.class, DisabledOutageSelfProbe.class);

        @Override
        public String toString() {
            return dependencyType.getSimpleName();
        }
    }

    static Stream<Arguments> activations() {
        return Stream.of(
                arguments(Pair.READINESS, Map.of(CONNECTORS_MONITOR, "true", TOMCAT_MONITOR_MODE, "monitor"),
                        TomcatReadinessMonitor.class),
                arguments(Pair.READINESS, Map.of(CONNECTORS_MONITOR, "true", TOMCAT_MONITOR_MODE, "active"),
                        TomcatReadinessMonitor.class),
                arguments(Pair.READINESS, Map.of(CONNECTORS_MONITOR, "true", TOMCAT_MONITOR_MODE, "off"),
                        DisabledReadinessMonitor.class),
                arguments(Pair.READINESS, Map.of(CONNECTORS_MONITOR, "false", TOMCAT_MONITOR_MODE, "active"),
                        DisabledReadinessMonitor.class),
                arguments(Pair.SYSTEM_LOAD, Map.of(CONNECTORS_MONITOR, "true", SYSTEM_LOAD_MONITOR, "true"),
                        SystemLoadMonitorServiceImpl.class),
                arguments(Pair.SYSTEM_LOAD, Map.of(CONNECTORS_MONITOR, "true", SYSTEM_LOAD_MONITOR, "false"),
                        SystemLoadMonitorServiceDisabled.class),
                arguments(Pair.SYSTEM_LOAD, Map.of(CONNECTORS_MONITOR, "false", SYSTEM_LOAD_MONITOR, "true"),
                        SystemLoadMonitorServiceDisabled.class),
                arguments(Pair.OUTAGE_SELF_PROBE,
                        Map.of(CONNECTORS_MONITOR, "true", SYSTEM_LOAD_MONITOR, "true", OUTAGE_PROBE, "true"),
                        OutageSelfProbeImpl.class),
                arguments(Pair.OUTAGE_SELF_PROBE,
                        Map.of(CONNECTORS_MONITOR, "true", SYSTEM_LOAD_MONITOR, "true", OUTAGE_PROBE, "false"),
                        DisabledOutageSelfProbe.class),
                arguments(Pair.OUTAGE_SELF_PROBE, Map.of(CONNECTORS_MONITOR, "true", SYSTEM_LOAD_MONITOR, "true"),
                        DisabledOutageSelfProbe.class));
    }

    @ParameterizedTest(name = "{0} with {1} is {2}")
    @MethodSource("activations")
    void theConditionsLeaveOneCandidateAndTheConsumerGetsIt(Pair pair, Map<String, Object> properties,
            Class<?> expected) {
        DefaultListableBeanFactory beanFactory = registerUnderConditions(properties, pair.primary(), pair.fallback());

        assertThat(beanFactory.getBeanNamesForType(pair.dependencyType())).hasSize(1);
        assertThat(resolveForConsumer(beanFactory, pair)).isInstanceOf(expected);
    }

    @ParameterizedTest(name = "{0} is off with the system load monitor")
    @MethodSource("outageProbeOnly")
    void theOutageProbeHasNoCandidateWhileTheSystemLoadMonitorIsOff(Pair pair, Map<String, Object> properties) {
        DefaultListableBeanFactory beanFactory = registerUnderConditions(properties, pair.primary(), pair.fallback());

        assertThat(beanFactory.getBeanNamesForType(pair.dependencyType())).isEmpty();
    }

    static Stream<Arguments> outageProbeOnly() {
        return Stream.of(
                arguments(Pair.OUTAGE_SELF_PROBE, Map.of(CONNECTORS_MONITOR, "true", SYSTEM_LOAD_MONITOR, "false",
                        OUTAGE_PROBE, "true")),
                arguments(Pair.OUTAGE_SELF_PROBE, Map.of(CONNECTORS_MONITOR, "false", OUTAGE_PROBE, "true")));
    }

    static Stream<Pair> pairs() {
        return Stream.of(Pair.READINESS, Pair.SYSTEM_LOAD, Pair.OUTAGE_SELF_PROBE);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pairs")
    void aContextHoldingBothCandidatesInjectsThePrimaryOne(Pair pair) {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        AnnotationConfigUtils.registerAnnotationConfigProcessors(beanFactory);
        for (Class<?> candidate : List.of(pair.primary(), pair.fallback())) {
            AnnotatedGenericBeanDefinition definition = new AnnotatedGenericBeanDefinition(candidate);
            AnnotationConfigUtils.processCommonDefinitionAnnotations(definition);
            beanFactory.registerBeanDefinition(
                    AnnotationBeanNameGenerator.INSTANCE.generateBeanName(definition, beanFactory), definition);
        }
        mockEveryCandidate(beanFactory, pair.primary(), pair.fallback());

        assertThat(beanFactory.getBeanNamesForType(pair.dependencyType())).hasSize(2);
        assertThat(resolveForConsumer(beanFactory, pair)).isInstanceOf(pair.primary());
    }

    private static DefaultListableBeanFactory registerUnderConditions(Map<String, Object> properties,
            Class<?>... candidates) {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", new HashMap<>(properties)));
        new AnnotatedBeanDefinitionReader(beanFactory, environment).register(candidates);
        mockEveryCandidate(beanFactory, candidates);
        return beanFactory;
    }

    /**
     * The candidates' own dependencies are not under test: each registered candidate is created as a mock of its
     * class, so what the consumer receives shows which definition Spring picked.
     */
    private static void mockEveryCandidate(DefaultListableBeanFactory beanFactory, Class<?>... candidates) {
        for (Class<?> candidate : candidates) {
            for (String name : beanFactory.getBeanNamesForType(candidate)) {
                ((AbstractBeanDefinition) beanFactory.getBeanDefinition(name))
                        .setInstanceSupplier(() -> mock(candidate));
            }
        }
    }

    /** Resolves the consumer's constructor parameter exactly as autowiring does for that constructor. */
    private static Object resolveForConsumer(DefaultListableBeanFactory beanFactory, Pair pair) {
        List<MethodParameter> injectionPoints = Arrays.stream(pair.consumer().getConstructors())
                .flatMap(constructor -> parametersOfType(constructor, pair.dependencyType()))
                .toList();
        assertThat(injectionPoints).hasSize(1);
        DependencyDescriptor descriptor = new DependencyDescriptor(injectionPoints.get(0), true);
        return beanFactory.resolveDependency(descriptor, "consumer");
    }

    private static Stream<MethodParameter> parametersOfType(Constructor<?> constructor, Class<?> type) {
        Class<?>[] parameterTypes = constructor.getParameterTypes();
        return IntStream.range(0, parameterTypes.length)
                .filter(index -> parameterTypes[index] == type)
                .mapToObj(index -> MethodParameter.forExecutable(constructor, index));
    }
}
