package com.adhar.kit.docs.integration;

import io.swagger.v3.oas.models.OpenAPI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The Micronaut integration against a document as micronaut-openapi writes it. */
class MicronautOpenApiIntegrationTest {

    private static final Map<String, String> SETTINGS = Map.of(
            "adhar.docs.title", "Order Service API",
            "adhar.docs.security.jwt-enabled", "true");

    @Test
    void theGeneratedDocumentIsFoundAndMergedWithTheSettings() {
        ClassLoader loader = getClass().getClassLoader();
        assertThat(MicronautOpenApiIntegration.generatedSpec(loader))
                .isEqualTo("META-INF/swagger/orders-service-1.4.yml");

        OpenAPI merged = MicronautOpenApiIntegration.mergedOpenApi(loader, SETTINGS::get);

        assertThat(merged.getInfo().getTitle()).isEqualTo("Order Service API");
        assertThat(merged.getInfo().getVersion()).isEqualTo("1.4");
        assertThat(merged.getPaths()).containsKey("/orders/{id}");
        assertThat(merged.getComponents().getSchemas()).containsKey("Order");
        assertThat(merged.getComponents().getSecuritySchemes()).containsKey("bearerAuth");
    }

    @Test
    void theMergedDocumentIsServedAsYamlInItsOwnVersion() {
        String yaml = MicronautOpenApiIntegration.mergedOpenApiYaml(getClass().getClassLoader(), SETTINGS::get);
        assertThat(yaml).contains("openapi: 3.0.1").contains("title: Order Service API")
                .contains("bearerAuth").contains("/orders/{id}");
    }

    @Test
    void anOpenApi31DocumentInAJarIsReadAndWrittenAs31(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("app.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            // Directory entries, as maven-jar-plugin writes them: the directory is what is looked up.
            out.putNextEntry(new JarEntry("META-INF/"));
            out.closeEntry();
            out.putNextEntry(new JarEntry("META-INF/swagger/"));
            out.closeEntry();
            put(out, "META-INF/swagger/views/swagger-ui/index.html", "<html/>");
            put(out, "META-INF/swagger/b-api-2.0.yaml", """
                    openapi: "3.1.0"
                    info:
                      title: b-api
                      version: "2.0"
                    paths: {}
                    """);
            put(out, "META-INF/swagger/z-api-1.0.yml", "openapi: 3.0.1\ninfo:\n  title: z\n  version: '1'\n");
        }
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            assertThat(MicronautOpenApiIntegration.generatedSpec(loader)).isEqualTo("META-INF/swagger/b-api-2.0.yaml");
            String yaml = MicronautOpenApiIntegration.mergedOpenApiYaml(loader, SETTINGS::get);
            assertThat(yaml).contains("openapi: 3.1.0").contains("title: Order Service API");
            assertThat(MicronautOpenApiIntegration.mergedOpenApi(loader, "META-INF/swagger/z-api-1.0.yml",
                    key -> null).getInfo().getTitle()).isEqualTo("z");
        }
    }

    @Test
    void withoutAGeneratedDocumentItSaysWhatIsMissing(@TempDir Path dir) throws IOException {
        try (URLClassLoader loader = new URLClassLoader(new URL[]{dir.toUri().toURL()}, null)) {
            assertThatThrownBy(() -> MicronautOpenApiIntegration.generatedSpec(loader))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("micronaut-openapi");
            assertThatThrownBy(() -> MicronautOpenApiIntegration.mergedOpenApi(loader, "META-INF/swagger/x.yml",
                    key -> null)).isInstanceOf(IllegalStateException.class).hasMessageContaining("x.yml");
        }
    }

    @Test
    void anUnparseableDocumentIsReportedByName(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("META-INF/swagger"));
        Files.writeString(dir.resolve("META-INF/swagger/broken.yml"), "openapi: 3.0.1\ninfo: [unclosed\n");
        try (URLClassLoader loader = new URLClassLoader(new URL[]{dir.toUri().toURL()}, null)) {
            assertThatThrownBy(() -> MicronautOpenApiIntegration.mergedOpenApi(loader, key -> null))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("broken.yml");
        }
    }

    @Test
    void theAnnotationOverlayIsAvailableToo() {
        OpenAPI overlay = MicronautOpenApiIntegration.overlayFor(OpenApiOverlayTest.AnnotatedApplication.class,
                key -> null);
        assertThat(overlay.getInfo().getTitle()).isEqualTo("Annotated");
        assertThat(MicronautOpenApiIntegration.createOpenAPI().title("Built").build().getInfo().getTitle())
                .isEqualTo("Built");
        assertThat(QuarkusOpenApiIntegration.createOpenAPI().title("Built").build().getInfo().getTitle())
                .isEqualTo("Built");
    }

    private static void put(JarOutputStream out, String name, String content) throws IOException {
        out.putNextEntry(new JarEntry(name));
        OutputStream stream = out;
        stream.write(content.getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }
}
