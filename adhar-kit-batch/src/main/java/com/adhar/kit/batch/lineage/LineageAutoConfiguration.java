package com.adhar.kit.batch.lineage;

import com.adhar.kit.batch.config.BatchAutoConfiguration;
import com.adhar.kit.batch.config.BatchProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lineage (design 0025 §5.11, D11, KIT-4.2): with {@code OPENLINEAGE_URL} set and the OpenLineage
 * Java client on the class path (an optional dependency of the kit), every job execution sends
 * START and COMPLETE / FAIL / ABORT events through {@link OpenLineageEmitter}. With the URL set and
 * the client missing, one WARN says so and no event is sent; without the URL nothing happens.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@AutoConfiguration(after = BatchAutoConfiguration.class, afterName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration"})
@ConditionalOnClass(Job.class)
@ConditionalOnBooleanProperty(name = "adhar.batch.enabled", matchIfMissing = true)
@ConditionalOnBean({Job.class, BatchProperties.class})
@ConditionalOnProperty(name = LineageSettings.URL)
public class LineageAutoConfiguration {

    /** With the OpenLineage client. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.openlineage.client.transports.HttpTransport")
    static class Emitting {

        @Bean
        @ConditionalOnMissingBean
        OpenLineageEmitter openLineageEmitter(Environment environment, BatchProperties properties,
                                              ObjectProvider<Job> jobs, ObjectProvider<LineageMeter> meters) {
            BatchProperties.Lineage lineage = properties.getLineage();
            return new OpenLineageEmitter(LineageSettings.from(environment::getProperty), lineage.getRequestTimeout(),
                    lineage.getFlushTimeout(), lineage.getQueueCapacity(),
                    name -> jobs.orderedStream().filter(job -> Objects.equals(job.getName(), name)).findFirst().orElse(null),
                    meters.getIfAvailable(() -> LineageMeter.NONE), Clock.systemUTC());
        }

        /** Counts events in Micrometer when the application has a registry. */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
        static class Metered {

            @Bean
            @ConditionalOnMissingBean
            @ConditionalOnBean(MeterRegistry.class)
            LineageMeter lineageMeter(MeterRegistry registry) {
                Map<String, Counter> counters = new ConcurrentHashMap<>();
                return result -> counters.computeIfAbsent(result, tag -> Counter.builder(OpenLineageEmitter.METER)
                        .description("OpenLineage events of batch runs, by what became of them")
                        .tag("result", tag)
                        .register(registry)).increment();
            }
        }
    }

    /** {@code OPENLINEAGE_URL} is set but the client is not on the class path. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("io.openlineage.client.transports.HttpTransport")
    static class Missing {

        @Bean
        InitializingBean openLineageClientMissing() {
            return () -> LoggerFactory.getLogger(LineageAutoConfiguration.class).warn(
                    "Batch lineage: OPENLINEAGE_URL is set but io.openlineage:openlineage-java is not on the class "
                            + "path; no lineage events are sent. Add the dependency to send them.");
        }
    }
}
