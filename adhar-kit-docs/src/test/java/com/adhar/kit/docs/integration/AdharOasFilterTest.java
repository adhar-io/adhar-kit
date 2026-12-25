package com.adhar.kit.docs.integration;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.openapi.api.SmallRyeOpenAPI;
import org.eclipse.microprofile.config.spi.ConfigProviderResolver;
import org.eclipse.microprofile.openapi.OASFactory;
import org.eclipse.microprofile.openapi.models.OpenAPI;
import org.eclipse.microprofile.openapi.models.security.SecurityScheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The filter run by SmallRye OpenAPI, the engine of quarkus-smallrye-openapi and Helidon MP
 * OpenAPI, the way those runtimes run it: named by {@code mp.openapi.filter}, instantiated with
 * its no-argument constructor, settings from MicroProfile Config.
 */
class AdharOasFilterTest {

    private static final String GENERATED = """
            openapi: 3.1.0
            info:
              title: orders-service API
              version: 1.0.0-SNAPSHOT
            servers:
            - url: https://existing
            paths:
              /orders:
                get:
                  responses:
                    "200":
                      description: OK
            """;

    private SmallRyeConfig config;

    @AfterEach
    void releaseConfig() {
        if (config != null) {
            ConfigProviderResolver.instance().releaseConfig(config);
        }
    }

    private SmallRyeConfig install(Map<String, String> properties) {
        config = new SmallRyeConfigBuilder()
                .withSources(new PropertiesConfigSource(properties, "test", 500))
                .build();
        ConfigProviderResolver.instance().registerConfig(config, Thread.currentThread().getContextClassLoader());
        return config;
    }

    private OpenAPI generate(SmallRyeConfig config) {
        return SmallRyeOpenAPI.builder()
                .withConfig(config)
                .withApplicationClassLoader(getClass().getClassLoader())
                .enableModelReader(false)
                .enableStandardStaticFiles(false)
                .enableAnnotationScan(false)
                .withCustomStaticFile(() -> new ByteArrayInputStream(GENERATED.getBytes(StandardCharsets.UTF_8)))
                .build()
                .model();
    }

    @Test
    void namedByMpOpenapiFilterItAppliesTheSettingsFromMicroProfileConfig() {
        SmallRyeConfig config = install(Map.of(
                QuarkusOpenApiIntegration.FILTER_PROPERTY, QuarkusOpenApiIntegration.FILTER_CLASS,
                "adhar.docs.title", "Order Service API",
                "adhar.docs.contact.name", "Orders team",
                "adhar.docs.license.name", "Apache 2.0",
                "adhar.docs.servers", "https://existing,https://orders.example.com",
                "adhar.docs.security.jwt-enabled", "true",
                "adhar.docs.security.api-key-enabled", "true"));

        OpenAPI document = generate(config);

        assertThat(document.getInfo().getTitle()).isEqualTo("Order Service API");
        assertThat(document.getInfo().getVersion()).isEqualTo("1.0.0-SNAPSHOT");
        assertThat(document.getInfo().getContact().getName()).isEqualTo("Orders team");
        assertThat(document.getInfo().getLicense().getName()).isEqualTo("Apache 2.0");
        assertThat(document.getPaths().getPathItem("/orders")).isNotNull();
        assertThat(document.getServers()).extracting(s -> s.getUrl())
                .containsExactly("https://existing", "https://orders.example.com");
        Map<String, SecurityScheme> schemes = document.getComponents().getSecuritySchemes();
        assertThat(schemes).containsOnlyKeys("bearerAuth", "apiKey");
        assertThat(schemes.get("bearerAuth").getType()).isEqualTo(SecurityScheme.Type.HTTP);
        assertThat(schemes.get("bearerAuth").getScheme()).isEqualTo("bearer");
        assertThat(schemes.get("bearerAuth").getBearerFormat()).isEqualTo("JWT");
        assertThat(schemes.get("apiKey").getType()).isEqualTo(SecurityScheme.Type.APIKEY);
        assertThat(schemes.get("apiKey").getIn()).isEqualTo(SecurityScheme.In.HEADER);
        assertThat(schemes.get("apiKey").getName()).isEqualTo("X-API-KEY");
        assertThat(document.getSecurity()).extracting(r -> r.getSchemes().keySet())
                .containsExactly(java.util.Set.of("bearerAuth"), java.util.Set.of("apiKey"));
    }

    @Test
    void withoutTheFilterPropertyTheDocumentIsUntouched() {
        OpenAPI document = generate(install(Map.of("adhar.docs.title", "Order Service API")));
        assertThat(document.getInfo().getTitle()).isEqualTo("orders-service API");
        assertThat(document.getComponents()).isNull();
    }

    @Test
    void disabledDocsLeaveTheDocumentAlone() {
        OpenAPI document = generate(install(Map.of(
                QuarkusOpenApiIntegration.FILTER_PROPERTY, QuarkusOpenApiIntegration.FILTER_CLASS,
                "adhar.docs.enabled", "false",
                "adhar.docs.title", "Order Service API")));
        assertThat(document.getInfo().getTitle()).isEqualTo("orders-service API");
    }

    @Test
    void anOverlayFromTheAnnotationAndSchemesTheDocumentAlreadyHas() {
        OpenAPI document = OASFactory.createOpenAPI()
                .components(OASFactory.createComponents().addSecurityScheme("bearerAuth",
                        OASFactory.createSecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")
                                .description("mine")))
                .addSecurityRequirement(OASFactory.createSecurityRequirement().addScheme("bearerAuth"));

        new AdharOasFilter(QuarkusOpenApiIntegration.overlayFor(OpenApiOverlayTest.AnnotatedApplication.class,
                key -> null)).filterOpenAPI(document);

        assertThat(document.getInfo().getTitle()).isEqualTo("Annotated");
        assertThat(document.getComponents().getSecuritySchemes().get("bearerAuth").getDescription()).isEqualTo("mine");
        assertThat(document.getComponents().getSecuritySchemes()).containsKey("apiKey");
        assertThat(document.getSecurity()).hasSize(2);
    }

    @Test
    void everySchemeTypeAndLocationTranslates() {
        io.swagger.v3.oas.models.OpenAPI overlay = new io.swagger.v3.oas.models.OpenAPI()
                .components(new io.swagger.v3.oas.models.Components()
                        .addSecuritySchemes("oidc", new io.swagger.v3.oas.models.security.SecurityScheme()
                                .type(io.swagger.v3.oas.models.security.SecurityScheme.Type.OPENIDCONNECT))
                        .addSecuritySchemes("mtls", new io.swagger.v3.oas.models.security.SecurityScheme()
                                .type(io.swagger.v3.oas.models.security.SecurityScheme.Type.MUTUALTLS))
                        .addSecuritySchemes("oauth2", new io.swagger.v3.oas.models.security.SecurityScheme()
                                .type(io.swagger.v3.oas.models.security.SecurityScheme.Type.OAUTH2))
                        .addSecuritySchemes("query", new io.swagger.v3.oas.models.security.SecurityScheme()
                                .type(io.swagger.v3.oas.models.security.SecurityScheme.Type.APIKEY)
                                .in(io.swagger.v3.oas.models.security.SecurityScheme.In.QUERY))
                        .addSecuritySchemes("cookie", new io.swagger.v3.oas.models.security.SecurityScheme()
                                .in(io.swagger.v3.oas.models.security.SecurityScheme.In.COOKIE)));
        OpenAPI document = OASFactory.createOpenAPI();

        new AdharOasFilter(overlay).filterOpenAPI(document);

        Map<String, SecurityScheme> schemes = document.getComponents().getSecuritySchemes();
        assertThat(schemes.get("oidc").getType()).isEqualTo(SecurityScheme.Type.OPENIDCONNECT);
        assertThat(schemes.get("mtls").getType()).isEqualTo(SecurityScheme.Type.MUTUALTLS);
        assertThat(schemes.get("oauth2").getType()).isEqualTo(SecurityScheme.Type.OAUTH2);
        assertThat(schemes.get("query").getIn()).isEqualTo(SecurityScheme.In.QUERY);
        assertThat(schemes.get("cookie").getIn()).isEqualTo(SecurityScheme.In.COOKIE);
        assertThat(schemes.get("cookie").getType()).isNull();
        assertThat(document.getInfo()).isNull();
    }

    @Test
    void aNullOverlayOrDocumentChangesNothing() {
        OpenAPI document = OASFactory.createOpenAPI();
        new AdharOasFilter(null).filterOpenAPI(document);
        new AdharOasFilter(new io.swagger.v3.oas.models.OpenAPI()).filterOpenAPI(null);
        assertThat(document.getInfo()).isNull();
    }
}
