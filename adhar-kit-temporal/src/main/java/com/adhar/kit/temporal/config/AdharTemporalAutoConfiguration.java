package com.adhar.kit.temporal.config;

import com.adhar.kit.temporal.auth.AdharTemporalAuthPlugin;
import com.adhar.kit.temporal.auth.ClientCredentialsSupplier;
import com.adhar.kit.temporal.converter.Jackson3Opt;
import com.adhar.kit.temporal.durable.AdharDurableWorkflows;
import com.adhar.kit.temporal.durable.KubernetesApi;
import com.adhar.kit.temporal.health.TemporalWorkerHealthIndicator;
import com.adhar.kit.temporal.lifecycle.GracefulWorkerShutdown;
import com.adhar.kit.temporal.search.AdharSearchAttributesInterceptor;
import com.adhar.kit.temporal.telemetry.TemporalMeterTags;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.worker.WorkerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.time.Clock;
import java.time.Duration;

/**
 * Configures the Temporal starter for the Adhar platform (design 0029 §10.2): the environment contract
 * ({@link TemporalEnvironmentPostProcessor}), validated at start; TLS and the Keycloak token as a stubs
 * plugin; readiness; graceful shutdown; the {@code AdharApplication} / {@code AdharEnvironment} search
 * attributes; tags on the SDK's meters; and {@link AdharDurableWorkflows}. Tracing needs nothing here: the
 * starter's own {@code OpenTracingAutoConfiguration} shims the application's OpenTelemetry bean.
 *
 * <p>{@code adhar.temporal.enabled=false} turns all of it off.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@AutoConfiguration(afterName = {
        "io.temporal.spring.boot.autoconfigure.ServiceStubsAutoConfiguration",
        "io.temporal.spring.boot.autoconfigure.RootNamespaceAutoConfiguration"})
@ConditionalOnBooleanProperty(name = "adhar.temporal.enabled", matchIfMissing = true)
@EnableConfigurationProperties(AdharTemporalProperties.class)
public class AdharTemporalAutoConfiguration {

    /**
     * The platform connection; validates the configuration first, so a pod with a half-configured
     * connection fails at once, naming the property.
     *
     * @param properties  adhar.temporal.*
     * @param environment for spring.temporal.namespace
     * @return the plugin the starter applies to its stubs
     */
    @Bean
    @ConditionalOnMissingBean
    public AdharTemporalAuthPlugin adharTemporalAuthPlugin(AdharTemporalProperties properties, Environment environment) {
        properties.validate(environment.getProperty("spring.temporal.namespace", "default"));
        ClientCredentialsSupplier tokens = properties.authenticated() ? new ClientCredentialsSupplier(properties.getOidc()) : null;
        return new AdharTemporalAuthPlugin(properties.getTls(), tokens);
    }

    /**
     * @param workers    the starter's worker factory, when the service is a worker
     * @param properties adhar.temporal.shutdown-timeout
     * @return stops polling, then waits for running tasks
     */
    @Bean
    @ConditionalOnMissingBean
    public GracefulWorkerShutdown adharTemporalGracefulWorkerShutdown(ObjectProvider<WorkerFactory> workers,
                                                                      AdharTemporalProperties properties) {
        return new GracefulWorkerShutdown(workers, properties.getShutdownTimeout());
    }

    /**
     * @param properties  adhar.temporal.search-attributes.*
     * @param environment for the application name and environment
     * @return the interceptor, when the attributes are stamped
     */
    @Bean
    @ConditionalOnMissingBean
    public AdharSearchAttributesInterceptor adharSearchAttributesInterceptor(AdharTemporalProperties properties,
                                                                             Environment environment) {
        if (!properties.stampsSearchAttributes()) {
            return new AdharSearchAttributesInterceptor(null, null);
        }
        return new AdharSearchAttributesInterceptor(application(properties, environment), deploymentEnvironment(properties, environment));
    }

    /**
     * @return the client for canvas workflows, as the pod's ServiceAccount
     */
    @Bean
    @ConditionalOnMissingBean
    public AdharDurableWorkflows adharDurableWorkflows() {
        Duration timeout = Duration.ofSeconds(15);
        return new AdharDurableWorkflows(KubernetesApi.inCluster(timeout), KubernetesApi.podNamespace(),
                Clock.systemUTC(), Duration.ofSeconds(1));
    }

    static String application(AdharTemporalProperties properties, Environment environment) {
        String app = properties.getSearchAttributes().getApplication();
        return app != null && !app.isBlank() ? app : environment.getProperty("spring.application.name");
    }

    static String deploymentEnvironment(AdharTemporalProperties properties, Environment environment) {
        String env = properties.getSearchAttributes().getEnvironment();
        if (env != null && !env.isBlank()) {
            return env;
        }
        String fromVariable = environment.getProperty("ADHAR_ENVIRONMENT");
        if (fromVariable != null && !fromVariable.isBlank()) {
            return fromVariable;
        }
        String namespace = environment.getProperty("POD_NAMESPACE");
        return namespace != null && !namespace.isBlank() ? namespace : "local";
    }

    /** Readiness, when Spring Boot's health support is present. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class Health {

        /**
         * @param stubs      the starter's stubs
         * @param workers    the starter's worker factory
         * @param properties the task queue and mode
         * @return readiness, registered as {@code temporal}
         */
        @Bean(name = "temporal")
        @ConditionalOnMissingBean(name = "temporal")
        TemporalWorkerHealthIndicator temporalHealthIndicator(ObjectProvider<WorkflowServiceStubs> stubs,
                                                              ObjectProvider<WorkerFactory> workers,
                                                              AdharTemporalProperties properties, Environment environment) {
            boolean worker = properties.getMode() == AdharTemporalProperties.Mode.WORKER
                    && environment.getProperty("spring.temporal.start-workers", Boolean.class, true);
            return new TemporalWorkerHealthIndicator(stubs, workers, properties.getTaskQueue(), worker);
        }
    }

    /** Tags on the SDK's meters, when Micrometer is present. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.config.MeterFilter")
    static class Metrics {

        @Bean
        @ConditionalOnMissingBean
        TemporalMeterTags adharTemporalMeterTags(AdharTemporalProperties properties, Environment environment) {
            return new TemporalMeterTags(application(properties, environment), deploymentEnvironment(properties, environment),
                    environment.getProperty("spring.temporal.namespace", "default"));
        }
    }

    /** adhar.temporal.jackson3=true, when Jackson 3 is present. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "tools.jackson.databind.ObjectMapper")
    @ConditionalOnBooleanProperty(name = "adhar.temporal.jackson3")
    static class Jackson3 {

        @Bean
        Jackson3Opt adharTemporalJackson3() {
            return new Jackson3Opt();
        }
    }
}
