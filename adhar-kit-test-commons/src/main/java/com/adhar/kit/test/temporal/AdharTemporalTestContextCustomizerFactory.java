package com.adhar.kit.test.temporal;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.TestContextAnnotationUtils;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.util.ClassUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Points an {@link AdharTemporalTest} context at the Temporal starter's in-process test server and
 * switches the platform's connection settings off. The properties sit directly below the test's own
 * inlined properties, so they win over {@code application.properties}, the environment and
 * {@code @TestPropertySource} files, and lose to the test.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class AdharTemporalTestContextCustomizerFactory implements ContextCustomizerFactory {

    /** The property source the customizer adds. */
    public static final String PROPERTY_SOURCE_NAME = "adharTemporalTest";

    private static final String INLINED = TestPropertySourceUtils.INLINED_PROPERTIES_PROPERTY_SOURCE_NAME;

    /**
     * Listed in spring.factories, so it runs for every Spring test of every project with test-commons
     * on its classpath. Without the SDK's test server (temporal-testing, which test-commons only
     * provides) it does nothing.
     */
    private static final boolean SUPPORTED = ClassUtils.isPresent("io.temporal.testing.TestWorkflowEnvironment",
            AdharTemporalTestContextCustomizerFactory.class.getClassLoader());

    /** The properties every {@link AdharTemporalTest} context gets. */
    static final Map<String, Object> PROPERTIES;

    static {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.temporal.test-server.enabled", "true");
        // No frontend address: the stubs are the test server's, and a target left from the
        // environment would only confuse what the test talks to.
        properties.put("spring.temporal.connection.target", "");
        properties.put("spring.temporal.connection.enable-https", "false");
        properties.put("adhar.temporal.tls.enabled", "false");
        properties.put("adhar.temporal.tls.server-name", "");
        properties.put("adhar.temporal.tls.ca-file", "");
        // All OIDC settings blank: one left set (from ADHAR_TEMPORAL_* in a CI pod, say) is half a
        // client, which adhar-kit-temporal refuses.
        properties.put("adhar.temporal.oidc.issuer", "");
        properties.put("adhar.temporal.oidc.token-url", "");
        properties.put("adhar.temporal.oidc.client-id", "");
        properties.put("adhar.temporal.oidc.client-secret-file", "");
        properties.put("adhar.temporal.search-attributes.enabled", "false");
        // No Kubernetes informers when app-ci runs the test inside a pod (as AdharBatchTest).
        properties.put("spring.main.cloud-platform", "none");
        PROPERTIES = Collections.unmodifiableMap(properties);
    }

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass, List<ContextConfigurationAttributes> attributes) {
        if (!SUPPORTED) {
            return null;
        }
        return TestContextAnnotationUtils.findMergedAnnotation(testClass, AdharTemporalTest.class) == null
                ? null : new Customizer();
    }

    /** Equal to every other, so Spring's context cache can share one context between equal tests. */
    private record Customizer() implements ContextCustomizer {

        @Override
        public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration configuration) {
            MapPropertySource source = new MapPropertySource(PROPERTY_SOURCE_NAME, PROPERTIES);
            MutablePropertySources sources = context.getEnvironment().getPropertySources();
            if (sources.contains(INLINED)) {
                sources.addAfter(INLINED, source);
            } else {
                sources.addFirst(source);
            }
        }
    }
}
