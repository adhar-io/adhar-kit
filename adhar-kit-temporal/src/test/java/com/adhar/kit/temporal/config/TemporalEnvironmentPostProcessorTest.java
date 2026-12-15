package com.adhar.kit.temporal.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** ADHAR_TEMPORAL_* reaches spring.temporal.* and adhar.temporal.* only where the application set nothing. */
class TemporalEnvironmentPostProcessorTest {

    private static final Map<String, Object> PLATFORM = Map.ofEntries(
            Map.entry("ADHAR_TEMPORAL_ADDRESS", "temporal-frontend.adhar-system.svc.cluster.local:7233"),
            Map.entry("ADHAR_TEMPORAL_NAMESPACE", "shop-dev"),
            Map.entry("ADHAR_TEMPORAL_TASK_QUEUE", "orders"),
            Map.entry("ADHAR_TEMPORAL_TLS", "true"),
            Map.entry("ADHAR_TEMPORAL_TLS_SERVER_NAME", "temporal-frontend.adhar-system.svc"),
            Map.entry("ADHAR_TEMPORAL_CA_FILE", "/etc/adhar/temporal-ca/ca.crt"),
            Map.entry("ADHAR_TEMPORAL_OIDC_ISSUER", "http://keycloak/realms/adhar"),
            Map.entry("ADHAR_TEMPORAL_OIDC_TOKEN_URL", "http://keycloak/realms/adhar/protocol/openid-connect/token"),
            Map.entry("ADHAR_TEMPORAL_OIDC_CLIENT_ID", "temporal-w-shop-dev-orders"),
            Map.entry("ADHAR_TEMPORAL_OIDC_CLIENT_SECRET_FILE", "/etc/adhar/temporal-client/clientSecret"),
            Map.entry("ADHAR_TEMPORAL_OIDC_CLIENT_ASSERTION_FILE", "/var/run/secrets/adhar/keycloak/token"),
            Map.entry("ADHAR_TEMPORAL_MODE", "worker"));

    private static StandardEnvironment environment(Map<String, Object> variables, Map<String, Object> application) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addLast(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
        environment.getPropertySources().addFirst(new MapPropertySource("application", application));
        new TemporalEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication());
        return environment;
    }

    @Test
    void thePlatformsEnvironmentFillsEveryKeyTheApplicationLeftUnset() {
        StandardEnvironment env = environment(PLATFORM, Map.of());

        assertThat(env.getProperty("spring.temporal.connection.target")).isEqualTo("temporal-frontend.adhar-system.svc.cluster.local:7233");
        assertThat(env.getProperty("spring.temporal.namespace")).isEqualTo("shop-dev");
        assertThat(env.getProperty("spring.temporal.connection.enable-https")).isEqualTo("true");
        assertThat(env.getProperty("spring.temporal.workers[0].task-queue")).isEqualTo("orders");
        assertThat(env.getProperty("adhar.temporal.task-queue")).isEqualTo("orders");
        assertThat(env.getProperty("adhar.temporal.tls.enabled")).isEqualTo("true");
        assertThat(env.getProperty("adhar.temporal.tls.server-name")).isEqualTo("temporal-frontend.adhar-system.svc");
        assertThat(env.getProperty("adhar.temporal.tls.ca-file")).isEqualTo("/etc/adhar/temporal-ca/ca.crt");
        assertThat(env.getProperty("adhar.temporal.oidc.issuer")).isEqualTo("http://keycloak/realms/adhar");
        assertThat(env.getProperty("adhar.temporal.oidc.token-url")).endsWith("/protocol/openid-connect/token");
        assertThat(env.getProperty("adhar.temporal.oidc.client-id")).isEqualTo("temporal-w-shop-dev-orders");
        assertThat(env.getProperty("adhar.temporal.oidc.client-secret-file")).isEqualTo("/etc/adhar/temporal-client/clientSecret");
        assertThat(env.getProperty("adhar.temporal.oidc.client-assertion-file")).isEqualTo("/var/run/secrets/adhar/keycloak/token");
        assertThat(env.getProperty("adhar.temporal.mode")).isEqualTo("worker");
        assertThat(env.getProperty("spring.temporal.start-workers")).isNull();
    }

    @Test
    void aKeyTheApplicationSetIsNeverOverridden() {
        StandardEnvironment env = environment(PLATFORM, Map.of(
                "spring.temporal.namespace", "mine",
                "spring.temporal.connection.target", "elsewhere:7233",
                "adhar.temporal.task-queue", "my-queue"));

        assertThat(env.getProperty("spring.temporal.namespace")).isEqualTo("mine");
        assertThat(env.getProperty("spring.temporal.connection.target")).isEqualTo("elsewhere:7233");
        assertThat(env.getProperty("adhar.temporal.task-queue")).isEqualTo("my-queue");
        assertThat(env.getPropertySources().stream().reduce((a, b) -> b).orElseThrow().getName())
                .as("the mapped values sit at the lowest precedence")
                .isEqualTo(TemporalEnvironmentPostProcessor.PROPERTY_SOURCE_NAME);
    }

    @Test
    void enableHttpsIsAlwaysExplicitAndFalseWhenNothingSaysTrue() {
        assertThat(environment(Map.of(), Map.of()).getProperty("spring.temporal.connection.enable-https")).isEqualTo("false");
        assertThat(environment(Map.of("ADHAR_TEMPORAL_TLS", "TRUE"), Map.of()).getProperty("spring.temporal.connection.enable-https"))
                .isEqualTo("true");
        // The application's own adhar.temporal.tls.enabled is what the kit's plugin uses, so HTTPS follows it.
        assertThat(environment(Map.of("ADHAR_TEMPORAL_TLS", "true"), Map.of("adhar.temporal.tls.enabled", "false"))
                .getProperty("spring.temporal.connection.enable-https")).isEqualTo("false");
    }

    @Test
    void theTaskQueueBecomesAWorkerOnlyWhenTheApplicationDeclaresNone() {
        assertThat(environment(PLATFORM, Map.of("spring.temporal.workers-auto-discovery.packages", "io.adhar.service"))
                .getProperty("spring.temporal.workers[0].task-queue")).isNull();
        assertThat(environment(PLATFORM, Map.of("spring.temporal.workers[0].task-queue", "explicit"))
                .getProperty("spring.temporal.workers[0].task-queue")).isEqualTo("explicit");
        assertThat(environment(PLATFORM, Map.of("spring.temporal.workers[0].name", "w"))
                .getProperty("spring.temporal.workers[0].task-queue")).isNull();
    }

    @Test
    void aClientNeverPolls() {
        Map<String, Object> variables = new LinkedHashMap<>(PLATFORM);
        variables.put("ADHAR_TEMPORAL_MODE", "Client");

        StandardEnvironment env = environment(variables, Map.of());

        assertThat(env.getProperty("adhar.temporal.mode")).isEqualToIgnoringCase("client");
        assertThat(env.getProperty("spring.temporal.start-workers")).isEqualTo("false");
        assertThat(env.getProperty("spring.temporal.workers[0].task-queue")).isNull();
        assertThat(env.getProperty("adhar.temporal.task-queue")).isEqualTo("orders");
    }

    @Test
    void anApplicationSetToClientModeNeverPollsEitherWay() {
        StandardEnvironment env = environment(PLATFORM, Map.of("adhar.temporal.mode", "client"));

        assertThat(env.getProperty("spring.temporal.start-workers")).isEqualTo("false");
    }

    @Test
    void blankVariablesCountAsUnset() {
        StandardEnvironment env = environment(Map.of("ADHAR_TEMPORAL_NAMESPACE", "  ", "ADHAR_TEMPORAL_ADDRESS", ""), Map.of());

        assertThat(env.getProperty("spring.temporal.namespace")).isNull();
        assertThat(env.getProperty("spring.temporal.connection.target")).isNull();
    }

    @Test
    void turnedOffTheKitAddsNothing() {
        StandardEnvironment env = environment(PLATFORM, Map.of("adhar.temporal.enabled", "false"));

        assertThat(env.getPropertySources().contains(TemporalEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
        assertThat(env.getProperty("spring.temporal.namespace")).isNull();
    }

    @Test
    void itRunsAfterTheApplicationsConfigurationIsLoaded() {
        assertThat(new TemporalEnvironmentPostProcessor().getOrder())
                .isGreaterThan(org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor.ORDER);
    }
}
