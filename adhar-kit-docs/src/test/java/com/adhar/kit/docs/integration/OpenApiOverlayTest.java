package com.adhar.kit.docs.integration;

import com.adhar.kit.docs.annotation.EnableOpenApiDocs;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenApiOverlayTest {

    @EnableOpenApiDocs(title = "Annotated", version = "2.0", description = "From the annotation",
            enableJwtSecurity = true, enableApiKeySecurity = true)
    static class AnnotatedApplication {
    }

    static class PlainApplication {
    }

    private static OpenAPI generated() {
        return new OpenAPI().info(new Info().title("generated").version("0.9").description("generated text"))
                .addServersItem(new Server().url("https://existing"));
    }

    @Test
    void onlyConfiguredSettingsAreInTheOverlay() {
        OpenAPI overlay = OpenApiOverlay.fromSettings(Map.of("adhar.docs.version", " 3.1 ")::get);

        OpenAPI merged = OpenApiOverlay.applyTo(generated(), overlay);

        assertThat(merged.getInfo().getTitle()).isEqualTo("generated");
        assertThat(merged.getInfo().getDescription()).isEqualTo("generated text");
        assertThat(merged.getInfo().getVersion()).isEqualTo("3.1");
        assertThat(merged.getComponents()).isNull();
        assertThat(merged.getSecurity()).isNull();
    }

    @Test
    void everySettingReachesTheDocument() {
        Map<String, String> settings = Map.ofEntries(
                Map.entry("adhar.docs.title", "Orders"),
                Map.entry("adhar.docs.version", "1.0"),
                Map.entry("adhar.docs.description", "Order management"),
                Map.entry("adhar.docs.terms-of-service-url", "https://terms"),
                Map.entry("adhar.docs.contact.name", "Team"),
                Map.entry("adhar.docs.contact.email", "team@example.com"),
                Map.entry("adhar.docs.license.name", "Apache 2.0"),
                Map.entry("adhar.docs.license.url", "https://license"),
                Map.entry("adhar.docs.servers", "https://existing, https://new ,"),
                Map.entry("adhar.docs.security.jwt-enabled", "true"),
                Map.entry("adhar.docs.security.api-key-enabled", "TRUE"),
                Map.entry("adhar.docs.security.api-key-header", "X-Key"),
                Map.entry("adhar.docs.security.oauth2-enabled", "true"),
                Map.entry("adhar.docs.security.basic-auth-enabled", "true"));

        OpenAPI merged = OpenApiOverlay.applyTo(generated(), OpenApiOverlay.fromSettings(settings::get));

        assertThat(merged.getInfo().getTitle()).isEqualTo("Orders");
        assertThat(merged.getInfo().getDescription()).isEqualTo("Order management");
        assertThat(merged.getInfo().getTermsOfService()).isEqualTo("https://terms");
        assertThat(merged.getInfo().getContact().getEmail()).isEqualTo("team@example.com");
        assertThat(merged.getInfo().getLicense().getUrl()).isEqualTo("https://license");
        assertThat(merged.getServers()).extracting(Server::getUrl).containsExactly("https://existing", "https://new");
        Map<String, SecurityScheme> schemes = merged.getComponents().getSecuritySchemes();
        assertThat(schemes).containsOnlyKeys("bearerAuth", "apiKey", "oauth2", "basicAuth");
        assertThat(schemes.get("bearerAuth").getBearerFormat()).isEqualTo("JWT");
        assertThat(schemes.get("apiKey").getName()).isEqualTo("X-Key");
        assertThat(schemes.get("apiKey").getIn()).isEqualTo(SecurityScheme.In.HEADER);
        assertThat(schemes.get("basicAuth").getScheme()).isEqualTo("basic");
        assertThat(merged.getSecurity()).hasSize(4);
    }

    @Test
    void disabledDocsMeanNoOverlayAndNoChange() {
        assertThat(OpenApiOverlay.fromSettings(Map.of("adhar.docs.enabled", "false",
                "adhar.docs.title", "ignored")::get)).isNull();
        OpenAPI document = generated();
        assertThat(OpenApiOverlay.applyTo(document, null).getInfo().getTitle()).isEqualTo("generated");
        assertThat(OpenApiOverlay.forApplication(AnnotatedApplication.class,
                Map.of("adhar.docs.enabled", "false")::get)).isNull();
    }

    @Test
    void whatTheDocumentAlreadyHasIsNeitherReplacedNorDuplicated() {
        SecurityScheme own = new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").description("mine");
        OpenAPI document = generated()
                .components(new Components().addSecuritySchemes("bearerAuth", own))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
        OpenAPI overlay = OpenApiOverlay.fromSettings(Map.of("adhar.docs.security.jwt-enabled", "true",
                "adhar.docs.servers", "https://existing")::get);

        OpenApiOverlay.applyTo(document, overlay);
        OpenApiOverlay.applyTo(document, overlay);

        assertThat(document.getComponents().getSecuritySchemes().get("bearerAuth")).isSameAs(own);
        assertThat(document.getSecurity()).hasSize(1);
        assertThat(document.getServers()).hasSize(1);
    }

    @Test
    void aDocumentWithoutInfoGetsOne() {
        OpenAPI merged = OpenApiOverlay.applyTo(new OpenAPI(),
                OpenApiOverlay.fromSettings(Map.of("adhar.docs.title", "Fresh")::get));
        assertThat(merged.getInfo().getTitle()).isEqualTo("Fresh");
    }

    @Test
    void configurationWinsOverTheAnnotation() {
        OpenAPI overlay = OpenApiOverlay.forApplication(AnnotatedApplication.class,
                Map.of("adhar.docs.title", "Configured")::get);

        assertThat(overlay.getInfo().getTitle()).isEqualTo("Configured");
        assertThat(overlay.getInfo().getVersion()).isEqualTo("2.0");
        assertThat(overlay.getInfo().getDescription()).isEqualTo("From the annotation");
        assertThat(overlay.getComponents().getSecuritySchemes()).containsOnlyKeys("bearerAuth", "apiKey");
    }

    @Test
    void withoutTheAnnotationOnlyConfigurationCounts() {
        OpenAPI overlay = OpenApiOverlay.forApplication(PlainApplication.class, key -> null);
        assertThat(overlay.getInfo().getTitle()).isNull();
        assertThat(overlay.getComponents()).isNull();
    }

    @Test
    void nullsAreRefused() {
        assertThatThrownBy(() -> OpenApiOverlay.fromSettings(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> OpenApiOverlay.applyTo(null, new OpenAPI())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> OpenApiOverlay.forApplication(null, key -> null))
                .isInstanceOf(NullPointerException.class);
    }
}
