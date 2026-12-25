package com.adhar.kit.resilience;

import com.adhar.kit.resilience.api.CircuitBreakerService;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link CircuitBreakerFacade}: the facade needs no framework, it runs on
 * Resilience4j wherever it is created.
 */
@DisplayName("CircuitBreakerFacade Tests")
class CircuitBreakerFacadeTest {

    private static CircuitBreakerRegistry smallWindow() {
        return CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMinutes(1))
                .build());
    }

    @Test
    @DisplayName("getInstance works without any framework and returns one instance")
    void getInstanceIsASingletonThatWorks() {
        CircuitBreakerFacade facade = CircuitBreakerFacade.getInstance();
        assertThat(facade).isSameAs(CircuitBreakerFacade.getInstance());
        assertThat(facade.execute("getInstance-" + System.nanoTime(), () -> "ok")).isEqualTo("ok");
    }

    @Test
    @DisplayName("repeated failures open the circuit, which then rejects calls without running them")
    void failuresOpenTheCircuit() {
        CircuitBreakerFacade facade = new CircuitBreakerFacade(smallWindow());
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> facade.execute("payments", () -> {
                throw new IllegalStateException("down");
            })).isInstanceOf(IllegalStateException.class);
        }
        assertThat(facade.getState("payments")).isEqualTo(CircuitBreakerService.State.OPEN);

        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> facade.execute("payments", calls::incrementAndGet))
                .isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(0);
        assertThat(facade.getMetrics("payments").getNumberOfNotPermittedCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("failures answered by a fallback still count towards opening the circuit")
    void fallbackFailuresStillOpenTheCircuit() {
        CircuitBreakerFacade facade = new CircuitBreakerFacade(smallWindow());
        for (int i = 0; i < 4; i++) {
            assertThat(facade.executeWithFallback("inventory", () -> {
                throw new IllegalStateException("down");
            }, () -> "cached")).isEqualTo("cached");
        }
        assertThat(facade.getState("inventory")).isEqualTo(CircuitBreakerService.State.OPEN);

        AtomicInteger calls = new AtomicInteger();
        assertThat(facade.executeWithFallback("inventory", () -> "live" + calls.incrementAndGet(), () -> "cached"))
                .isEqualTo("cached");
        assertThat(calls).hasValue(0);

        facade.reset("inventory");
        assertThat(facade.getState("inventory")).isEqualTo(CircuitBreakerService.State.CLOSED);
    }
}
