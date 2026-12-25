package com.adhar.kit.docs.integration;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.openapi.OASFactory;
import org.eclipse.microprofile.openapi.OASFilter;
import org.eclipse.microprofile.openapi.models.Components;
import org.eclipse.microprofile.openapi.models.OpenAPI;
import org.eclipse.microprofile.openapi.models.info.Contact;
import org.eclipse.microprofile.openapi.models.info.Info;
import org.eclipse.microprofile.openapi.models.info.License;
import org.eclipse.microprofile.openapi.models.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.models.security.SecurityScheme;
import org.eclipse.microprofile.openapi.models.servers.Server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Applies adhar-kit's OpenAPI settings to the document SmallRye OpenAPI generates, in any
 * MicroProfile OpenAPI runtime: Quarkus ({@code quarkus-smallrye-openapi}), Helidon MP
 * ({@code helidon-microprofile-openapi}), Open Liberty, WildFly.
 *
 * <p>Register it as the MicroProfile OpenAPI filter:</p>
 * <pre>
 * mp.openapi.filter=com.adhar.kit.docs.integration.AdharOasFilter
 * adhar.docs.title=Order Service API
 * adhar.docs.version=1.0.0
 * adhar.docs.security.jwt-enabled=true
 * </pre>
 *
 * <p>The runtime instantiates the filter with its no-argument constructor, which reads the
 * {@code adhar.docs.*} settings ({@link OpenApiOverlay}) from MicroProfile Config. Configured info
 * fields replace the generated ones; servers, security schemes and global security requirements are
 * added unless the document already has them. Paths and schemas are never touched.</p>
 */
public class AdharOasFilter implements OASFilter {

    private final io.swagger.v3.oas.models.OpenAPI overlay;

    /** Reads the settings from MicroProfile Config: the constructor the runtime calls. */
    public AdharOasFilter() {
        this(OpenApiOverlay.fromSettings(microProfileConfig()));
    }

    /**
     * Applies the given overlay.
     *
     * @param overlay from {@link OpenApiOverlay}; {@code null} makes the filter a no-op
     */
    public AdharOasFilter(io.swagger.v3.oas.models.OpenAPI overlay) {
        this.overlay = overlay;
    }

    private static Function<String, String> microProfileConfig() {
        Config config = ConfigProvider.getConfig();
        return key -> config.getOptionalValue(key, String.class).orElse(null);
    }

    @Override
    public void filterOpenAPI(OpenAPI openAPI) {
        if (overlay == null || openAPI == null) {
            return;
        }
        applyInfo(openAPI);
        applyServers(openAPI);
        applySecuritySchemes(openAPI);
        applySecurityRequirements(openAPI);
    }

    private void applyInfo(OpenAPI openAPI) {
        io.swagger.v3.oas.models.info.Info from = overlay.getInfo();
        if (from == null) {
            return;
        }
        Info info = openAPI.getInfo() == null ? OASFactory.createInfo() : openAPI.getInfo();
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
            Contact contact = OASFactory.createContact()
                    .name(from.getContact().getName())
                    .email(from.getContact().getEmail())
                    .url(from.getContact().getUrl());
            info.setContact(contact);
        }
        if (from.getLicense() != null) {
            License license = OASFactory.createLicense()
                    .name(from.getLicense().getName())
                    .url(from.getLicense().getUrl());
            info.setLicense(license);
        }
        openAPI.setInfo(info);
    }

    private void applyServers(OpenAPI openAPI) {
        if (overlay.getServers() == null) {
            return;
        }
        for (io.swagger.v3.oas.models.servers.Server server : overlay.getServers()) {
            List<Server> existing = openAPI.getServers();
            boolean present = existing != null
                    && existing.stream().anyMatch(s -> Objects.equals(s.getUrl(), server.getUrl()));
            if (!present) {
                openAPI.addServer(OASFactory.createServer().url(server.getUrl()).description(server.getDescription()));
            }
        }
    }

    private void applySecuritySchemes(OpenAPI openAPI) {
        if (overlay.getComponents() == null || overlay.getComponents().getSecuritySchemes() == null) {
            return;
        }
        if (openAPI.getComponents() == null) {
            openAPI.setComponents(OASFactory.createComponents());
        }
        Components components = openAPI.getComponents();
        for (Map.Entry<String, io.swagger.v3.oas.models.security.SecurityScheme> entry
                : overlay.getComponents().getSecuritySchemes().entrySet()) {
            Map<String, SecurityScheme> existing = components.getSecuritySchemes();
            if (existing == null || !existing.containsKey(entry.getKey())) {
                components.addSecurityScheme(entry.getKey(), toMicroProfile(entry.getValue()));
            }
        }
    }

    private static SecurityScheme toMicroProfile(io.swagger.v3.oas.models.security.SecurityScheme from) {
        SecurityScheme scheme = OASFactory.createSecurityScheme()
                .description(from.getDescription())
                .scheme(from.getScheme())
                .bearerFormat(from.getBearerFormat())
                .name(from.getName());
        if (from.getType() != null) {
            scheme.setType(switch (from.getType()) {
                case APIKEY -> SecurityScheme.Type.APIKEY;
                case HTTP -> SecurityScheme.Type.HTTP;
                case OAUTH2 -> SecurityScheme.Type.OAUTH2;
                case OPENIDCONNECT -> SecurityScheme.Type.OPENIDCONNECT;
                case MUTUALTLS -> SecurityScheme.Type.MUTUALTLS;
            });
        }
        if (from.getIn() != null) {
            scheme.setIn(switch (from.getIn()) {
                case HEADER -> SecurityScheme.In.HEADER;
                case QUERY -> SecurityScheme.In.QUERY;
                case COOKIE -> SecurityScheme.In.COOKIE;
            });
        }
        return scheme;
    }

    private void applySecurityRequirements(OpenAPI openAPI) {
        if (overlay.getSecurity() == null) {
            return;
        }
        List<SecurityRequirement> existing = openAPI.getSecurity() == null ? List.of() : openAPI.getSecurity();
        List<List<String>> present = new ArrayList<>();
        for (SecurityRequirement requirement : existing) {
            present.add(requirement.getSchemes() == null ? List.of() : List.copyOf(requirement.getSchemes().keySet()));
        }
        for (io.swagger.v3.oas.models.security.SecurityRequirement requirement : overlay.getSecurity()) {
            List<String> names = List.copyOf(requirement.keySet());
            if (!present.contains(names)) {
                SecurityRequirement mp = OASFactory.createSecurityRequirement();
                names.forEach(mp::addScheme);
                openAPI.addSecurityRequirement(mp);
                present.add(names);
            }
        }
    }
}
