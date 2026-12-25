package com.adhar.kit.starter;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Framework-neutral source of truth for which Adhar Kit modules are enabled.
 *
 * <p>{@link AdharFacade} consults an {@code AdharModuleAccess} before
 * constructing or returning any sub-facade, so a module that is toggled off
 * (for example via {@code adhar.kit.modules.<name>.enabled=false} on Spring
 * Boot) is never initialized and cannot be accessed. The same instance is
 * used by {@code AdharKitModuleRegistry} on Spring Boot, so both components
 * agree on module state at all times.</p>
 *
 * <p>Module ids are plain strings (e.g. {@code "cache"}, {@code "ai"},
 * {@code "event-sourcing"}) matching the ids used by the module registry and
 * the {@code adhar.kit.modules.*} configuration properties.</p>
 *
 * <p>On Spring Boot the switches come from {@code AdharKitProperties}. Everywhere else
 * {@link #fromConfiguration()} reads the same keys, {@code adhar.kit.modules.<id>=true|false},
 * from system properties, environment variables ({@code ADHAR_KIT_MODULES_<ID>}, with
 * {@code -} written as {@code _} or left out) and MicroProfile Config when the application has it
 * (Quarkus {@code application.properties}, Helidon MP {@code microprofile-config.properties}).
 * {@link AdharFacade#getInstance()} uses it. Outside Spring Boot a module nobody switched is
 * enabled; Spring Boot's own defaults ({@code ai}, {@code grpc} and the other optional modules
 * off) belong to its property binding.</p>
 *
 * @since 0.1.0
 */
public final class AdharModuleAccess {

    /** Access instance under which every module id resolves to enabled. */
    public static final AdharModuleAccess ALL_ENABLED = new AdharModuleAccess(Map.of(), true);

    /** Configuration prefix of the module switches: {@code adhar.kit.modules.<id>}. */
    public static final String PROPERTY_PREFIX = "adhar.kit.modules.";

    /** Every module id the switches understand. */
    public static final List<String> MODULE_IDS = List.of(
            "logging", "metrics", "tracing", "resilience", "cache", "health", "messaging",
            "persistence", "security", "config", "docs", "grpc", "ai", "analytics", "kubernetes",
            "dapr", "graphql", "batch", "notification", "event-sourcing", "perf-profiler", "rewrite");

    private final Map<String, Boolean> toggles;
    private final boolean defaultEnabled;

    private AdharModuleAccess(Map<String, Boolean> toggles, boolean defaultEnabled) {
        this.toggles = Map.copyOf(toggles);
        this.defaultEnabled = defaultEnabled;
    }

    /**
     * Builds an access object from an explicit id-to-enabled map. Any module
     * id not present in the map defaults to enabled, so newly introduced
     * modules stay opt-out rather than silently disabled.
     */
    public static AdharModuleAccess of(Map<String, Boolean> toggles) {
        return new AdharModuleAccess(toggles, true);
    }

    /**
     * Reads the module switches from system properties, environment variables and, when the
     * application has it, MicroProfile Config, in that order (the first one that names a module
     * wins). See the class documentation for the key spellings.
     *
     * @return the access object; modules nobody switched are enabled
     */
    public static AdharModuleAccess fromConfiguration() {
        return fromProperties(defaultLookup());
    }

    /**
     * Builds an access object from a property lookup, asked once per module for
     * {@code adhar.kit.modules.<id>} (and {@code adhar.kit.modules.<id>.enabled}). A value other
     * than {@code true}/{@code false} (any case) is ignored.
     *
     * @param lookup returns the property value, or {@code null} when it is not set
     * @return the access object; modules the lookup does not name are enabled
     */
    public static AdharModuleAccess fromProperties(Function<String, String> lookup) {
        Map<String, Boolean> toggles = new LinkedHashMap<>();
        for (String id : MODULE_IDS) {
            Boolean value = parse(lookup.apply(PROPERTY_PREFIX + id));
            if (value == null) {
                value = parse(lookup.apply(PROPERTY_PREFIX + id + ".enabled"));
            }
            if (value != null) {
                toggles.put(id, value);
            }
        }
        return of(toggles);
    }

    /**
     * The lookup {@link #fromConfiguration()} uses, so an integration with its own configuration
     * source (Micronaut's {@code Environment}) can consult it after its own.
     *
     * @return system properties, then environment variables, then MicroProfile Config
     */
    public static Function<String, String> defaultLookup() {
        Function<String, String> microProfile = microProfileConfigLookup();
        return key -> {
            String value = System.getProperty(key);
            if (value == null) {
                value = environmentValue(key);
            }
            if (value == null) {
                value = microProfile.apply(key);
            }
            return value;
        };
    }

    private static Boolean parse(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "true" -> Boolean.TRUE;
            case "false" -> Boolean.FALSE;
            default -> null;
        };
    }

    private static String environmentValue(String key) {
        String upper = key.toUpperCase(Locale.ROOT).replace('.', '_');
        String value = System.getenv(upper.replace('-', '_'));
        if (value == null) {
            value = System.getenv(upper.replace("-", ""));
        }
        return value;
    }

    /**
     * MicroProfile Config through reflection: the API is on the classpath only in applications
     * that use it, and an API without an implementation throws, which means "not available".
     */
    private static Function<String, String> microProfileConfigLookup() {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            if (loader == null) {
                loader = AdharModuleAccess.class.getClassLoader();
            }
            Class<?> provider = Class.forName("org.eclipse.microprofile.config.ConfigProvider", true, loader);
            Object config = provider.getMethod("getConfig").invoke(null);
            Method getOptionalValue = Class.forName("org.eclipse.microprofile.config.Config", true, loader)
                    .getMethod("getOptionalValue", String.class, Class.class);
            return key -> {
                try {
                    return ((Optional<?>) getOptionalValue.invoke(config, key, String.class))
                            .map(Object::toString).orElse(null);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return key -> null;
        }
    }

    /** Returns whether the given module id is currently enabled. */
    public boolean isEnabled(String moduleId) {
        return toggles.getOrDefault(moduleId, defaultEnabled);
    }

    /** Returns the ids explicitly toggled off. */
    public Set<String> disabledModuleIds() {
        return toggles.entrySet().stream()
                .filter(e -> !e.getValue())
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
