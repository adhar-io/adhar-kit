package com.adhar.kit.rewrite.recipe.quarkus;

import org.junit.jupiter.api.Test;
import org.openrewrite.Recipe;
import org.openrewrite.config.Environment;
import org.openrewrite.config.YamlResourceLoader;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class MigrateToQuarkusLatestTest {

    private final String yaml = MigrateToQuarkusLatest.getYamlDefinition();

    @Test
    void yaml_targetsQuarkus4() {
        assertThat(yaml).contains("displayName: Migrate to Quarkus 4.0");
        assertThat(yaml).contains("artifactId: quarkus-bom").contains("newVersion: 4.0.x");
        assertThat(yaml).contains("artifactId: quarkus-maven-plugin");
    }

    @Test
    void yaml_renamesDroppedRelocations() {
        assertThat(yaml).contains("oldArtifactId: quarkus-junit5\n")
                .contains("newArtifactId: quarkus-junit\n")
                .contains("newArtifactId: quarkus-web-dependency-locator");
    }

    @Test
    void yaml_renamesRemovedConfigKeys() {
        assertThat(yaml).contains("newPropertyKey: quarkus.smallrye-health.ui.enabled")
                .contains("newPropertyKey: quarkus.cache.redis.expire-after-write")
                .contains("newPropertyKey: quarkus.micrometer.binder.http-server.match-patterns");
    }

    @Test
    void yaml_doesNotMoveHttpPortOrHostToNonexistentRestKeys() {
        // quarkus.rest.port / quarkus.rest.host do not exist: renaming to them silently
        // dropped an application's port/host configuration.
        assertThat(yaml).doesNotContain("quarkus.rest.port").doesNotContain("quarkus.rest.host");
    }

    @Test
    void yaml_movesPrometheusRegistryPackage() {
        assertThat(yaml).contains("oldPackageName: io.micrometer.prometheus\n")
                .contains("newPackageName: io.micrometer.prometheusmetrics");
    }

    @Test
    void yaml_loadsAsOpenRewriteRecipe() {
        Environment env = Environment.builder()
                .load(new YamlResourceLoader(
                        new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)),
                        URI.create("adhar:quarkus-latest.yml"),
                        new Properties()))
                .build();

        Recipe recipe = env.activateRecipes("com.adhar.kit.rewrite.recipe.quarkus.MigrateToQuarkusLatest");

        // Every entry must resolve: an unknown recipe name is silently dropped by the
        // loader (the former ChangeDependencyArtifactId entries were all lost that way).
        assertThat(recipe.getRecipeList()).hasSize(27);
    }
}
