package com.adhar.kit.temporal.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Maps the {@code ADHAR_TEMPORAL_*} environment the {@code DurableWorker} composes (design 0029 §10.2) onto
 * the Temporal starter's {@code spring.temporal.*} and the kit's {@code adhar.temporal.*} - ONLY for keys
 * the application left unset: the values sit in a property source at the LOWEST precedence, so anything
 * the application configures wins.
 *
 * <table>
 *   <caption>The environment contract</caption>
 *   <tr><th>Variable</th><th>Property</th></tr>
 *   <tr><td>ADHAR_TEMPORAL_ADDRESS</td><td>spring.temporal.connection.target</td></tr>
 *   <tr><td>ADHAR_TEMPORAL_NAMESPACE</td><td>spring.temporal.namespace (never {@code <ns>.adhar})</td></tr>
 *   <tr><td>ADHAR_TEMPORAL_TASK_QUEUE</td><td>adhar.temporal.task-queue; and spring.temporal.workers[0].task-queue
 *       when the application declares neither workers nor workers-auto-discovery and is not a client</td></tr>
 *   <tr><td>ADHAR_TEMPORAL_TLS</td><td>adhar.temporal.tls.enabled, and spring.temporal.connection.enable-https,
 *       which is ALWAYS set (false when nothing says true): the starter otherwise switches HTTPS on by
 *       itself when it sees an API key</td></tr>
 *   <tr><td>ADHAR_TEMPORAL_TLS_SERVER_NAME, ADHAR_TEMPORAL_CA_FILE</td><td>adhar.temporal.tls.server-name, .ca-file</td></tr>
 *   <tr><td>ADHAR_TEMPORAL_OIDC_{ISSUER,TOKEN_URL,CLIENT_ID,CLIENT_SECRET_FILE,CLIENT_ASSERTION_FILE}</td><td>adhar.temporal.oidc.*</td></tr>
 *   <tr><td>ADHAR_TEMPORAL_MODE</td><td>adhar.temporal.mode; {@code client} also sets spring.temporal.start-workers=false</td></tr>
 * </table>
 *
 * <p>Nothing is added when {@code adhar.temporal.enabled=false}.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class TemporalEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** The property source holding the mapped values. */
    public static final String PROPERTY_SOURCE_NAME = "adharTemporalEnvironment";

    /** After application.properties/yaml are loaded, so the application's own keys are visible. */
    public static final int ORDER = ConfigDataEnvironmentPostProcessor.ORDER + 10;

    private static final Map<String, String> KIT_PROPERTIES = Map.of(
            "ADHAR_TEMPORAL_TASK_QUEUE", "adhar.temporal.task-queue",
            "ADHAR_TEMPORAL_MODE", "adhar.temporal.mode",
            "ADHAR_TEMPORAL_TLS", "adhar.temporal.tls.enabled",
            "ADHAR_TEMPORAL_TLS_SERVER_NAME", "adhar.temporal.tls.server-name",
            "ADHAR_TEMPORAL_CA_FILE", "adhar.temporal.tls.ca-file",
            "ADHAR_TEMPORAL_OIDC_ISSUER", "adhar.temporal.oidc.issuer",
            "ADHAR_TEMPORAL_OIDC_TOKEN_URL", "adhar.temporal.oidc.token-url",
            "ADHAR_TEMPORAL_OIDC_CLIENT_ID", "adhar.temporal.oidc.client-id",
            "ADHAR_TEMPORAL_OIDC_CLIENT_SECRET_FILE", "adhar.temporal.oidc.client-secret-file",
            "ADHAR_TEMPORAL_OIDC_CLIENT_ASSERTION_FILE", "adhar.temporal.oidc.client-assertion-file");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getProperty("adhar.temporal.enabled", Boolean.class, true)) {
            return;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        KIT_PROPERTIES.forEach((variable, property) -> {
            String value = variable(environment, variable);
            if (value != null) {
                values.put(property, "ADHAR_TEMPORAL_MODE".equals(variable) ? value.toLowerCase(Locale.ROOT) : value);
            }
        });
        putIfPresent(values, "spring.temporal.connection.target", variable(environment, "ADHAR_TEMPORAL_ADDRESS"));
        putIfPresent(values, "spring.temporal.namespace", variable(environment, "ADHAR_TEMPORAL_NAMESPACE"));

        // Always explicit (F-17): the application's adhar.temporal.tls.enabled, else ADHAR_TEMPORAL_TLS, else false.
        String tls = environment.getProperty("adhar.temporal.tls.enabled");
        if (tls == null) {
            tls = variable(environment, "ADHAR_TEMPORAL_TLS");
        }
        values.put("spring.temporal.connection.enable-https", Boolean.toString(Boolean.parseBoolean(tls)));

        String mode = environment.getProperty("adhar.temporal.mode");
        if (mode == null) {
            mode = variable(environment, "ADHAR_TEMPORAL_MODE");
        }
        boolean client = "client".equalsIgnoreCase(mode);
        if (client) {
            values.put("spring.temporal.start-workers", "false");
        }
        String queue = variable(environment, "ADHAR_TEMPORAL_TASK_QUEUE");
        if (queue != null && !client && !declares(environment, "spring.temporal.workers")
                && !declares(environment, "spring.temporal.workers-auto-discovery")) {
            values.put("spring.temporal.workers[0].task-queue", queue);
        }
        environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, values));
    }

    /** True when any property source has a value at or below {@code name}, in any relaxed form. */
    static boolean declares(ConfigurableEnvironment environment, String name) {
        ConfigurationPropertyName key = ConfigurationPropertyName.of(name);
        for (ConfigurationPropertySource source : ConfigurationPropertySources.get(environment)) {
            if (source.getConfigurationProperty(key) != null
                    || source.containsDescendantOf(key) == ConfigurationPropertyState.PRESENT) {
                return true;
            }
        }
        return false;
    }

    private static String variable(ConfigurableEnvironment environment, String name) {
        String value = environment.getProperty(name);
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static void putIfPresent(Map<String, Object> values, String property, String value) {
        if (value != null) {
            values.put(property, value);
        }
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
