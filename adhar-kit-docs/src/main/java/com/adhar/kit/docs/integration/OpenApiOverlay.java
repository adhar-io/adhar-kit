package com.adhar.kit.docs.integration;

import com.adhar.kit.docs.annotation.EnableOpenApiDocs;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * What adhar-kit adds to an OpenAPI document a framework generated: info, servers and security
 * schemes, built from the {@code adhar.docs.*} settings or an {@link EnableOpenApiDocs} annotation
 * and applied ON TOP of the generated document (its paths and schemas are never touched).
 *
 * <p>Only what is configured is in the overlay: a setting nobody made leaves the generated value
 * alone, so a title set with the framework's own annotation survives unless {@code adhar.docs.title}
 * says otherwise.</p>
 *
 * <h2>Settings</h2>
 * <p>The keys are the Spring Boot ones ({@code DocsProperties}, prefix {@code adhar.docs}) plus the
 * security switches, read from whatever configuration the runtime has (MicroProfile Config,
 * Micronaut's {@code Environment}, system properties):</p>
 * <ul>
 *   <li>{@code adhar.docs.enabled} - {@code false} turns the overlay off</li>
 *   <li>{@code adhar.docs.title}, {@code .version}, {@code .description}, {@code .terms-of-service-url}</li>
 *   <li>{@code adhar.docs.contact.name|email|url}, {@code adhar.docs.license.name|url}</li>
 *   <li>{@code adhar.docs.servers} - comma-separated server URLs</li>
 *   <li>{@code adhar.docs.security.jwt-enabled}, {@code .api-key-enabled} (header
 *       {@code .api-key-header}, default {@code X-API-KEY}), {@code .oauth2-enabled},
 *       {@code .basic-auth-enabled} - each adds its scheme and a global requirement</li>
 * </ul>
 */
public final class OpenApiOverlay {

    /** Configuration prefix shared with the Spring Boot properties. */
    public static final String PREFIX = "adhar.docs.";

    static final String BEARER = "bearerAuth";
    static final String API_KEY = "apiKey";
    static final String OAUTH2 = "oauth2";
    static final String BASIC = "basicAuth";

    private OpenApiOverlay() {
    }

    /**
     * Builds the overlay from configuration.
     *
     * @param settings returns the value of a key, or {@code null} when it is not set
     * @return the overlay; {@code null} when {@code adhar.docs.enabled=false}
     */
    public static OpenAPI fromSettings(Function<String, String> settings) {
        Objects.requireNonNull(settings, "settings");
        Function<String, String> value = key -> {
            String v = settings.apply(PREFIX + key);
            return v == null || v.isBlank() ? null : v.trim();
        };
        if ("false".equalsIgnoreCase(value.apply("enabled"))) {
            return null;
        }
        OpenAPI overlay = new OpenAPI();
        overlay.setOpenapi(null);

        Info info = new Info()
                .title(value.apply("title"))
                .version(value.apply("version"))
                .description(value.apply("description"))
                .termsOfService(value.apply("terms-of-service-url"));
        if (value.apply("contact.name") != null || value.apply("contact.email") != null
                || value.apply("contact.url") != null) {
            info.contact(new Contact().name(value.apply("contact.name"))
                    .email(value.apply("contact.email")).url(value.apply("contact.url")));
        }
        if (value.apply("license.name") != null) {
            info.license(new License().name(value.apply("license.name")).url(value.apply("license.url")));
        }
        overlay.info(info);

        String servers = value.apply("servers");
        if (servers != null) {
            Arrays.stream(servers.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                    .forEach(url -> overlay.addServersItem(new Server().url(url)));
        }

        String apiKeyHeader = value.apply("security.api-key-header");
        addSecurity(overlay,
                "true".equalsIgnoreCase(value.apply("security.jwt-enabled")),
                "true".equalsIgnoreCase(value.apply("security.api-key-enabled")),
                apiKeyHeader == null ? "X-API-KEY" : apiKeyHeader,
                "true".equalsIgnoreCase(value.apply("security.oauth2-enabled")),
                "true".equalsIgnoreCase(value.apply("security.basic-auth-enabled")));
        return overlay;
    }

    /**
     * Builds the overlay from the annotation on an application class.
     *
     * @param annotation the application's {@code @EnableOpenApiDocs}
     * @return the overlay
     */
    public static OpenAPI fromAnnotation(EnableOpenApiDocs annotation) {
        Objects.requireNonNull(annotation, "annotation");
        OpenAPI overlay = new OpenAPI();
        overlay.setOpenapi(null);
        overlay.info(new Info()
                .title(annotation.title())
                .version(annotation.version())
                .description(annotation.description().isEmpty() ? null : annotation.description()));
        addSecurity(overlay, annotation.enableJwtSecurity(), annotation.enableApiKeySecurity(), "X-API-KEY",
                false, false);
        return overlay;
    }

    /**
     * The overlay for an application class: its {@link EnableOpenApiDocs} (if it has one) with the
     * settings applied over it, so configuration wins over the annotation.
     *
     * @param applicationClass the application class
     * @param settings         returns a configuration value or {@code null}
     * @return the overlay; {@code null} when {@code adhar.docs.enabled=false}
     */
    public static OpenAPI forApplication(Class<?> applicationClass, Function<String, String> settings) {
        Objects.requireNonNull(applicationClass, "applicationClass");
        OpenAPI configured = fromSettings(settings);
        if (configured == null) {
            return null;
        }
        EnableOpenApiDocs annotation = applicationClass.getAnnotation(EnableOpenApiDocs.class);
        return annotation == null ? configured : applyTo(fromAnnotation(annotation), configured);
    }

    private static void addSecurity(OpenAPI overlay, boolean jwt, boolean apiKey, String apiKeyHeader,
                                    boolean oauth2, boolean basic) {
        if (jwt) {
            addScheme(overlay, BEARER, new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")
                    .bearerFormat("JWT").description("JWT Bearer token authentication"));
        }
        if (apiKey) {
            addScheme(overlay, API_KEY, new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                    .in(SecurityScheme.In.HEADER).name(apiKeyHeader).description("API Key authentication"));
        }
        if (oauth2) {
            addScheme(overlay, OAUTH2, new SecurityScheme().type(SecurityScheme.Type.OAUTH2)
                    .description("OAuth2 authentication"));
        }
        if (basic) {
            addScheme(overlay, BASIC, new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic")
                    .description("Basic authentication"));
        }
    }

    private static void addScheme(OpenAPI overlay, String name, SecurityScheme scheme) {
        if (overlay.getComponents() == null) {
            overlay.components(new Components());
        }
        overlay.getComponents().addSecuritySchemes(name, scheme);
        overlay.addSecurityItem(new SecurityRequirement().addList(name));
    }

    /**
     * Applies an overlay to a swagger-core document (what Micronaut OpenAPI and springdoc produce):
     * configured info fields replace the generated ones, servers and security schemes are added
     * unless the document already has one of that URL or name, and global security requirements
     * are added unless already present.
     *
     * @param target  the generated document, changed in place
     * @param overlay the kit's overlay; {@code null} changes nothing
     * @return {@code target}
     */
    public static OpenAPI applyTo(OpenAPI target, OpenAPI overlay) {
        Objects.requireNonNull(target, "target");
        if (overlay == null) {
            return target;
        }
        Info from = overlay.getInfo();
        if (from != null) {
            Info info = target.getInfo() == null ? new Info() : target.getInfo();
            if (from.getTitle() != null) {
                info.setTitle(from.getTitle());
            }
            if (from.getVersion() != null) {
                info.setVersion(from.getVersion());
            }
            if (from.getDescription() != null) {
                info.setDescription(from.getDescription());
            }
            if (from.getTermsOfService() != null) {
                info.setTermsOfService(from.getTermsOfService());
            }
            if (from.getContact() != null) {
                info.setContact(from.getContact());
            }
            if (from.getLicense() != null) {
                info.setLicense(from.getLicense());
            }
            target.setInfo(info);
        }
        if (overlay.getServers() != null) {
            for (Server server : overlay.getServers()) {
                boolean present = target.getServers() != null
                        && target.getServers().stream().anyMatch(s -> Objects.equals(s.getUrl(), server.getUrl()));
                if (!present) {
                    target.addServersItem(server);
                }
            }
        }
        if (overlay.getComponents() != null && overlay.getComponents().getSecuritySchemes() != null) {
            if (target.getComponents() == null) {
                target.setComponents(new Components());
            }
            for (Map.Entry<String, SecurityScheme> scheme : overlay.getComponents().getSecuritySchemes().entrySet()) {
                Map<String, SecurityScheme> existing = target.getComponents().getSecuritySchemes();
                if (existing == null || !existing.containsKey(scheme.getKey())) {
                    target.getComponents().addSecuritySchemes(scheme.getKey(), scheme.getValue());
                }
            }
        }
        if (overlay.getSecurity() != null) {
            List<SecurityRequirement> security = target.getSecurity() == null
                    ? new ArrayList<>() : new ArrayList<>(target.getSecurity());
            for (SecurityRequirement requirement : overlay.getSecurity()) {
                if (!security.contains(requirement)) {
                    security.add(requirement);
                }
            }
            target.setSecurity(security);
        }
        return target;
    }
}
