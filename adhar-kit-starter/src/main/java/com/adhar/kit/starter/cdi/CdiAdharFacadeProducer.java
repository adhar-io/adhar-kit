package com.adhar.kit.starter.cdi;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.starter.AdharFacade;
import com.adhar.kit.starter.AdharFacadeBindings;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Singleton;

/**
 * CDI producer for {@link AdharFacade}, for Quarkus (ArC) and Helidon MP (Weld) alike.
 *
 * <pre>{@code
 * @ApplicationScoped
 * public class OrderService {
 *     @Inject AdharFacade adhar;
 * }
 * }</pre>
 *
 * <p>One producer serves both containers, so neither sees two {@code AdharFacade} beans. The class
 * is {@code @ApplicationScoped}, a bean-defining annotation for both ArC and Weld's
 * {@code annotated} discovery of the starter's {@code beans.xml}. The produced bean is
 * {@code @Singleton} (no client proxy): the injected object is {@link AdharFacade#getInstance()}
 * itself, the instance static code sees too.</p>
 *
 * <p>When the container calls it, the producer</p>
 * <ul>
 *   <li>declares the running framework to {@link FrameworkDetector}: {@link Framework#QUARKUS}
 *       under ArC, {@link Framework#HELIDON} under Helidon MP (any other CDI container declares
 *       nothing);</li>
 *   <li>creates the facade with the module switches from MicroProfile Config
 *       ({@code adhar.kit.modules.<id>=false} in {@code application.properties} or
 *       {@code microprofile-config.properties}), unless it already exists;</li>
 *   <li>binds it to the container's {@link MeterRegistry}, {@link OpenTelemetry} and
 *       {@link CircuitBreakerRegistry} beans when they exist ({@code quarkus-micrometer},
 *       {@code quarkus-opentelemetry}, ...), see {@link AdharFacadeBindings}.</li>
 * </ul>
 */
@ApplicationScoped
public class CdiAdharFacadeProducer {

    private static final String HELIDON_MP_MARKER = "io.helidon.microprofile.cdi.Main";

    /**
     * @param beanManager            identifies the CDI container
     * @param meterRegistry          the container's registry, if it has one
     * @param openTelemetry          the container's OpenTelemetry, if it has one
     * @param circuitBreakerRegistry the container's Resilience4j registry, if it has one
     * @return the process-wide facade
     */
    @Produces
    @Singleton
    public AdharFacade adharFacade(BeanManager beanManager,
                                   Instance<MeterRegistry> meterRegistry,
                                   Instance<OpenTelemetry> openTelemetry,
                                   Instance<CircuitBreakerRegistry> circuitBreakerRegistry) {
        FrameworkDetector.declare(containerFramework(beanManager));
        return AdharFacadeBindings.bind(AdharFacade.getInstance(),
                resolve(meterRegistry), resolve(openTelemetry), resolve(circuitBreakerRegistry));
    }

    static Framework containerFramework(BeanManager beanManager) {
        if (beanManager != null && beanManager.getClass().getName().startsWith("io.quarkus.arc.")) {
            return Framework.QUARKUS;
        }
        if (isPresent(HELIDON_MP_MARKER)) {
            return Framework.HELIDON;
        }
        return Framework.OTHER;
    }

    private static <T> T resolve(Instance<T> instance) {
        return instance != null && instance.isResolvable() ? instance.get() : null;
    }

    private static boolean isPresent(String className) {
        try {
            Class.forName(className, false, CdiAdharFacadeProducer.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
