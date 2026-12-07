package com.adhar.kit.resilience.config;

import java.time.Duration;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The kit's Resilience4j registries are defaults: when Resilience4j's own Spring
 * Boot auto-configuration is on the classpath, ITS registries must be the ones in
 * the context, because only they bind {@code resilience4j.<pattern>.instances.*}.
 *
 * <p>Run as an application on Spring Cloud CircuitBreaker 5.1 sees it: the
 * classpath carries resilience4j-spring-boot4 (package {@code springboot}), not
 * resilience4j-spring-boot3, so the kit's nested
 * {@code @ImportAutoConfiguration} of the spring-boot3 classes does not apply and
 * only the auto-configuration ORDER decides. When the kit went first, its
 * default registry won, Resilience4j's backed off, and a named instance tuned to
 * a sliding window of four ran on the kit's hundred - a gateway route's breaker
 * that never opened in its test.
 */
class ResilienceRegistryPrecedenceTest {

    // Hide resilience4j-spring-boot3 the way an application's classpath does
    // when Spring Cloud brings resilience4j-spring-boot4 instead.
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("io.github.resilience4j.springboot3"))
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
}
