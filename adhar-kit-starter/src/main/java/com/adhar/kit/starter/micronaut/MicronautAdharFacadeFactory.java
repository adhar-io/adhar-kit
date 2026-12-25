package com.adhar.kit.starter.micronaut;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.starter.AdharFacade;
import com.adhar.kit.starter.AdharFacadeBindings;
import com.adhar.kit.starter.AdharModuleAccess;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Secondary;
import io.micronaut.context.env.Environment;
import io.opentelemetry.api.OpenTelemetry;

import java.util.function.Function;

/**
 * Micronaut factory for {@link AdharFacade}. The starter is compiled with Micronaut's annotation
 * processor, so the jar carries the bean definition and Micronaut finds it with no code in the
 * application:
 *
 * <pre>{@code
 * @Controller("/orders")
 * public class OrderController {
 *     @Inject AdharFacade adhar;
 * }
 * }</pre>
 *
 * <p>The bean is {@link Context} (created when the context starts) so the framework is declared
 * before application code runs, and {@link Secondary}: an application that still defines its own
 * {@code AdharFacade} bean wins without an ambiguity error. When Micronaut creates it, the factory</p>
 * <ul>
 *   <li>declares {@link Framework#MICRONAUT} to {@link FrameworkDetector};</li>
 *   <li>creates the facade with the module switches read from Micronaut's {@link Environment}
 *       first ({@code adhar.kit.modules.<id>: false} in {@code application.yml}), then system
 *       properties and environment variables, unless it already exists;</li>
 *   <li>binds it to the context's {@link MeterRegistry} ({@code micronaut-micrometer}),
 *       {@link OpenTelemetry} ({@code micronaut-tracing-opentelemetry}) and
 *       {@link CircuitBreakerRegistry} beans when they exist, see {@link AdharFacadeBindings}.</li>
 * </ul>
 *
 * <p>The method carries no CDI scope annotation, so Quarkus ArC (which reads the same jar) does not
 * mistake it for a producer.</p>
 */
@Factory
public class MicronautAdharFacadeFactory {

    /**
     * @param environment            Micronaut's environment, for the module switches
     * @param meterRegistry          the context's registry, if it has one
     * @param openTelemetry          the context's OpenTelemetry, if it has one
     * @param circuitBreakerRegistry the context's Resilience4j registry, if it has one
     * @return the process-wide facade
     */
    @Context
    @Secondary
    public AdharFacade adharFacade(Environment environment,
                                   BeanProvider<MeterRegistry> meterRegistry,
                                   BeanProvider<OpenTelemetry> openTelemetry,
                                   BeanProvider<CircuitBreakerRegistry> circuitBreakerRegistry) {
        FrameworkDetector.declare(Framework.MICRONAUT);
        Function<String, String> fallback = AdharModuleAccess.defaultLookup();
        AdharModuleAccess access = AdharModuleAccess.fromProperties(key ->
                environment.getProperty(key, String.class).orElseGet(() -> fallback.apply(key)));
        return AdharFacadeBindings.bind(AdharFacade.getInstance(access),
                resolve(meterRegistry), resolve(openTelemetry), resolve(circuitBreakerRegistry));
    }

    private static <T> T resolve(BeanProvider<T> provider) {
        return provider != null && provider.isPresent() ? provider.get() : null;
    }
}
