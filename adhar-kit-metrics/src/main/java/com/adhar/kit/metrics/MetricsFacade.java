package com.adhar.kit.metrics;

import com.adhar.kit.metrics.api.MetricsService;
import com.adhar.kit.metrics.micrometer.MicrometerMetricsService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Supplier;

/**
 * Metrics facade: counters, timers and gauges on Micrometer, the same on every runtime.
 *
 * <p>The facade records into a Micrometer {@link MeterRegistry}. {@link #getInstance()} uses
 * {@link Metrics#globalRegistry}, which Spring Boot, Quarkus ({@code quarkus-micrometer}) and
 * Helidon feed by default; a container that hands over its own registry gets a facade bound to it
 * through {@link #MetricsFacade(MeterRegistry)} (the starter's CDI producer and Micronaut factory
 * do this when the container has a {@code MeterRegistry} bean). There is no per-framework adapter
 * to select, so the facade works the same on Spring Boot, Quarkus, Micronaut, Helidon, Vert.x and
 * plain Java.</p>
 *
 * <pre>{@code
 * MetricsFacade metrics = MetricsFacade.getInstance();
 * metrics.increment("orders.created", "region", "eu");
 * Order order = metrics.recordTime("order.creation", () -> process(request));
 * metrics.gauge("queue.depth", queue::size);
 * }</pre>
 *
 * <p>The global registry is a composite: it records nothing until a concrete registry (Prometheus,
 * OTLP, {@code SimpleMeterRegistry}, ...) is added to it, which every framework's Micrometer
 * integration does.</p>
 *
 * @author Adhar Platform Team
 * @since 1.0.0
 * @see MetricsService
 * @see MicrometerMetricsService
 */
public class MetricsFacade implements MetricsService {

    private static final Logger log = LoggerFactory.getLogger(MetricsFacade.class);

    private static volatile MetricsFacade instance;

    private final MetricsService delegate;

    /**
     * Creates a facade recording into the given registry.
     *
     * @param meterRegistry the registry, typically the container's {@code MeterRegistry} bean
     */
    public MetricsFacade(MeterRegistry meterRegistry) {
        this(new MicrometerMetricsService(meterRegistry));
    }

    /**
     * Creates a facade over any {@link MetricsService}.
     *
     * @param delegate the service every call is delegated to
     */
    public MetricsFacade(MetricsService delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate must not be null");
        }
        this.delegate = delegate;
        log.debug("Initialized MetricsFacade with {}", delegate.getClass().getSimpleName());
    }

    /**
     * Returns the process-wide facade, recording into {@link Metrics#globalRegistry}.
     *
     * @return the singleton MetricsFacade instance
     */
    public static MetricsFacade getInstance() {
        if (instance == null) {
            synchronized (MetricsFacade.class) {
                if (instance == null) {
                    instance = new MetricsFacade(Metrics.globalRegistry);
                }
            }
        }
        return instance;
    }

    /**
     * Creates or retrieves a Counter metric.
     * <p>
     * Counters are monotonically increasing values used to track events like
     * requests, orders, errors, etc. Once created, the same counter instance
     * is returned for the same name and tags combination.
     * </p>
     *
     * <p><b>Example:</b></p>
     * <pre>{@code
     * Counter counter = metrics.counter("orders.created", "region", "us-east-1");
     * counter.increment();
     * counter.increment(5); // Increment by 5
     * }</pre>
     *
     * @param name the counter name (e.g., "orders.created", "api.requests")
     * @param tags optional tag key-value pairs for dimensional metrics
     * @return Counter instance
     */
    @Override
    public Counter counter(String name, String... tags) {
        return delegate.counter(name, tags);
    }

    /**
     * Creates or retrieves a Timer metric.
     * <p>
     * Timers track both the rate and latency of events. They're ideal for measuring
     * operation durations like API calls, database queries, or business operations.
     * </p>
     *
     * <p><b>Example:</b></p>
     * <pre>{@code
     * Timer timer = metrics.timer("api.response.time", "endpoint", "/orders");
     *
     * // Manual timing
     * Timer.Sample sample = Timer.start();
     * processRequest();
     * sample.stop(timer);
     *
     * // Or record duration directly
     * timer.record(Duration.ofMillis(150));
     * }</pre>
     *
     * @param name the timer name (e.g., "api.response.time", "db.query.duration")
     * @param tags optional tag key-value pairs for dimensional metrics
     * @return Timer instance
     */
    @Override
    public Timer timer(String name, String... tags) {
        return delegate.timer(name, tags);
    }

    /**
     * Creates or updates a Gauge metric.
     * <p>
     * Gauges track current values that can go up or down, like memory usage,
     * active connections, queue depth, etc. The supplier is called each time
     * the gauge is sampled.
     * </p>
     *
     * <p><b>Example:</b></p>
     * <pre>{@code
     * // JVM memory gauge
     * metrics.gauge("jvm.memory.used",
     *     () -> Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
     * );
     *
     * // Active connections gauge
     * metrics.gauge("db.connections.active",
     *     connectionPool::getActiveCount,
     *     "pool", "primary"
     * );
     * }</pre>
     *
     * @param name the gauge name (e.g., "jvm.memory.used", "queue.depth")
     * @param supplier function that returns the current value
     * @param tags optional tag key-value pairs for dimensional metrics
     * @param <T> the numeric type (Integer, Long, Double, etc.)
     * @return the value returned by the supplier
     */
    @Override
    public <T extends Number> T gauge(String name, Supplier<T> supplier, String... tags) {
        return delegate.gauge(name, supplier, tags);
    }

    /**
     * Records the execution time of an operation.
     * <p>
     * This convenience method wraps an operation, measures its execution time,
     * and records it to a timer. It handles exceptions gracefully and ensures
     * timing is recorded even if the operation fails.
     * </p>
     *
     * <p><b>Example:</b></p>
     * <pre>{@code
     * // Measure database query time
     * List<Order> orders = metrics.recordTime("db.query.orders", () -> {
     *     return orderRepository.findAll();
     * });
     *
     * // Measure API call time
     * String response = metrics.recordTime("external.api.call", () -> {
     *     return restClient.get("/api/data");
     * });
     * }</pre>
     *
     * @param name the timer name
     * @param operation the operation to time
     * @param <T> the return type of the operation
     * @return the result of the operation
     * @throws RuntimeException if the operation throws an exception (re-thrown after recording time)
     */
    @Override
    public <T> T recordTime(String name, Supplier<T> operation) {
        return delegate.recordTime(name, operation);
    }

    /**
     * Increments a counter by 1.
     * <p>
     * Convenience method that creates a counter if it doesn't exist and increments
     * it by 1. This is the most common operation for tracking events.
     * </p>
     *
     * <p><b>Example:</b></p>
     * <pre>{@code
     * // Track order creation
     * metrics.increment("orders.created");
     *
     * // Track API requests with tags
     * metrics.increment("api.requests",
     *     "endpoint", "/orders",
     *     "method", "POST",
     *     "status", "200"
     * );
     * }</pre>
     *
     * @param name the counter name
     * @param tags optional tag key-value pairs
     */
    @Override
    public void increment(String name, String... tags) {
        delegate.increment(name, tags);
    }

    /**
     * Increments a counter by a specific amount.
     * <p>
     * Use this when you need to increment by more than 1, such as tracking
     * batch sizes, aggregated counts, or weighted events.
     * </p>
     *
     * <p><b>Example:</b></p>
     * <pre>{@code
     * // Track batch processing
     * int batchSize = 100;
     * metrics.increment("records.processed", batchSize);
     *
     * // Track weighted events
     * double orderValue = 1250.50;
     * metrics.increment("revenue.total", orderValue, "currency", "USD");
     * }</pre>
     *
     * @param name the counter name
     * @param amount the amount to increment by (must be positive)
     * @param tags optional tag key-value pairs
     */
    @Override
    public void increment(String name, double amount, String... tags) {
        delegate.increment(name, amount, tags);
    }
}

