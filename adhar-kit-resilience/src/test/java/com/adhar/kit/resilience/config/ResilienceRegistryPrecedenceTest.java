package com.adhar.kit.resilience.config;

import java.time.Duration;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.spring6.circuitbreaker.configure.CircuitBreakerAspect;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The kit's Resilience4j registries are defaults: when Resilience4j's own Spring
 * Boot auto-configuration is on the classpath, ITS registries must be the ones in
 * the context, because only they bind {@code resilience4j.<pattern>.instances.*}.
 *
 * <p>The classpath carries resilience4j-spring-boot4 (package {@code springboot}),
 * the module the kit depends on and the one Spring Cloud CircuitBreaker 5.1
 * brings, and the auto-configuration ORDER decides. When the kit went first, its
 * default registry won, Resilience4j's backed off, and a named instance tuned to
 * a sliding window of four ran on the kit's hundred - a gateway route's breaker
 * that never opened in its test.
 */
class ResilienceRegistryPrecedenceTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ResilienceAutoConfiguration.class,
                    io.github.resilience4j.springboot.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration.class,
                    io.github.resilience4j.springboot.timelimiter.autoconfigure.TimeLimiterAutoConfiguration.class))
            .withPropertyValues(
                    "resilience4j.circuitbreaker.instances.orders.sliding-window-size=4",
                    "resilience4j.circuitbreaker.instances.orders.minimum-number-of-calls=4",
                    "resilience4j.timelimiter.instances.orders.timeout-duration=2s");

    @Test
    void namedCircuitBreakerInstancesKeepTheirResilience4jSettings() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(CircuitBreakerRegistry.class);
            CircuitBreakerConfig config = context.getBean(CircuitBreakerRegistry.class)
                    .circuitBreaker("orders").getCircuitBreakerConfig();
            assertThat(config.getSlidingWindowSize()).isEqualTo(4);
            assertThat(config.getMinimumNumberOfCalls()).isEqualTo(4);
        });
    }

    @Test
    void namedTimeLimiterInstancesKeepTheirResilience4jSettings() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(TimeLimiterRegistry.class);
            assertThat(context.getBean(TimeLimiterRegistry.class).timeLimiter("orders")
                    .getTimeLimiterConfig().getTimeoutDuration()).isEqualTo(Duration.ofSeconds(2));
        });
    }

    /**
     * With only the kit's auto-configuration registered, its nested
     * {@code @ImportAutoConfiguration} must still bring Resilience4j's own Spring Boot 4
     * auto-configurations, whose aspect is what makes {@code @CircuitBreaker} on a bean
     * method do anything at all. (Named-instance binding is the two tests above: in an
     * application those auto-configurations are registered on their own and ordered first.)
     */
    @Test
    void kitAloneImportsResilience4jSpringBoot4Aspects() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ResilienceAutoConfiguration.class))
                .run(context -> assertThat(context).hasSingleBean(CircuitBreakerAspect.class));
    }
}
