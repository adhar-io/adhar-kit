package com.adhar.kit.resilience.spring;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkAdapter;
import com.adhar.kit.resilience.api.CircuitBreakerService;
import com.adhar.kit.resilience.resilience4j.Resilience4jCircuitBreakerService;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Service;

/**
 * Spring Boot bean for the circuit breaker service, on the application's
 * {@link CircuitBreakerRegistry} bean (configured from {@code resilience4j.circuitbreaker.*}).
 *
 * <p>The behaviour is {@link Resilience4jCircuitBreakerService}'s, which every other runtime uses
 * too; this class only makes it a Spring bean and reports {@link Framework#SPRING_BOOT}.</p>
 *
 * @author Adhar Platform Team
 * @since 1.1.0
 */
@Service
@ConditionalOnClass(name = "org.springframework.boot.SpringApplication")
public class SpringCircuitBreakerAdapter extends Resilience4jCircuitBreakerService
        implements FrameworkAdapter<CircuitBreakerService> {

    /**
     * @param circuitBreakerRegistry the application's registry
     */
    public SpringCircuitBreakerAdapter(CircuitBreakerRegistry circuitBreakerRegistry) {
        super(circuitBreakerRegistry);
    }

    @Override
    public Framework getSupportedFramework() {
        return Framework.SPRING_BOOT;
    }

    @Override
    public CircuitBreakerService getService() {
        return this;
    }
}
