package com.adhar.kit.rewrite.recipe.quarkus;

/**
 * Generates OpenRewrite YAML recipe definitions for migrating Quarkus applications
 * to the latest 4.0 line.
 *
 * <p>Covers the mechanical part of the official
 * <a href="https://github.com/quarkusio/quarkus/wiki/Migration-Guide-4.0">Quarkus 4.0
 * migration guide</a>:</p>
 * <ul>
 *   <li>Quarkus platform BOM and {@code quarkus-maven-plugin} upgrade to 4.0.x</li>
 *   <li>Extension renames (3.x: resteasy-reactive to rest; 4.0: quarkus-junit5 to quarkus-junit, ...)</li>
 *   <li>Config properties whose old names were removed in 4.0 ({@code *.enable} to {@code *.enabled}, ...)</li>
 *   <li>Micrometer's Prometheus registry package move</li>
 *   <li>javax.* to jakarta.* namespace migration</li>
 * </ul>
 *
 * <p>Deliberately NOT automated, because a key-for-key rename would be wrong:
 * the Jackson 2 to 3 package move, {@code @DefaultBean} to {@code @Reserve} (which also
 * needs {@code @Priority}, or the bean is disabled), the gRPC server merge into the HTTP
 * server ({@code quarkus.grpc.server.port} collides with {@code quarkus.http.port}),
 * {@code quarkus.vertx.prefer-native-transport} (boolean to enum) and keys that have
 * sub-properties ({@code quarkus.log.console.json}, {@code quarkus.log.console.async}).
 * Run {@code quarkus update --stream=4.0} for those.</p>
 *
 * @author Adhar Platform Team
 * @since 1.0.0
 */
public final class MigrateToQuarkusLatest {

    private MigrateToQuarkusLatest() {}

    /**
     * Returns the YAML recipe definition for Quarkus latest migration.
     *
     * @return YAML string defining the composite migration recipe
     */
    public static String getYamlDefinition() {
        return """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.adhar.kit.rewrite.recipe.quarkus.MigrateToQuarkusLatest
                displayName: Migrate to Quarkus 4.0
                description: >-
                  Migrates Quarkus 3.x applications to 4.0 with platform upgrade,
                  extension renames, removed config property names, and Jakarta EE compliance.
                recipeList:
                  # Platform upgrade (Quarkus 4 requires Java 21+)
                  - org.openrewrite.maven.UpgradeDependencyVersion:
                      groupId: io.quarkus.platform
                      artifactId: quarkus-bom
                      newVersion: 4.0.x
                  - org.openrewrite.maven.UpgradeDependencyVersion:
                      groupId: io.quarkus
                      artifactId: quarkus-bom
                      newVersion: 4.0.x
                  - org.openrewrite.maven.UpgradePluginVersion:
                      groupId: io.quarkus.platform
                      artifactId: quarkus-maven-plugin
                      newVersion: 4.0.x
                  - org.openrewrite.maven.UpgradePluginVersion:
                      groupId: io.quarkus
                      artifactId: quarkus-maven-plugin
                      newVersion: 4.0.x
                  # Extension renames (3.x)
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-resteasy-reactive
                      newArtifactId: quarkus-rest
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-resteasy-reactive-jackson
                      newArtifactId: quarkus-rest-jackson
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-smallrye-reactive-messaging
                      newArtifactId: quarkus-messaging
                  # Extension renames (4.0: relocations dropped)
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-junit5
                      newArtifactId: quarkus-junit
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-junit5-component
                      newArtifactId: quarkus-junit-component
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-junit5-mockito
                      newArtifactId: quarkus-junit-mockito
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-webjars-locator
                      newArtifactId: quarkus-web-dependency-locator
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-hibernate-search-orm-coordination-outbox-polling
                      newArtifactId: quarkus-hibernate-search-orm-outbox-polling
                  - org.openrewrite.maven.ChangeDependencyGroupIdAndArtifactId:
                      oldGroupId: io.quarkus
                      oldArtifactId: quarkus-hibernate-panache-next
                      newArtifactId: quarkus-data-hibernate
                  # Config property names removed in 4.0
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.smallrye-health.ui.enable
                      newPropertyKey: quarkus.smallrye-health.ui.enabled
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.smallrye-openapi.enable
                      newPropertyKey: quarkus.smallrye-openapi.enabled
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.swagger-ui.enable
                      newPropertyKey: quarkus.swagger-ui.enabled
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.log.console.enable
                      newPropertyKey: quarkus.log.console.enabled
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.log.file.enable
                      newPropertyKey: quarkus.log.file.enabled
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.log.syslog.enable
                      newPropertyKey: quarkus.log.syslog.enabled
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.log.socket.enable
                      newPropertyKey: quarkus.log.socket.enabled
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.cache.redis.ttl
                      newPropertyKey: quarkus.cache.redis.expire-after-write
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.micrometer.binder.vertx.match-patterns
                      newPropertyKey: quarkus.micrometer.binder.http-server.match-patterns
                  - org.openrewrite.properties.ChangePropertyKey:
                      oldPropertyKey: quarkus.micrometer.binder.vertx.ignore-patterns
                      newPropertyKey: quarkus.micrometer.binder.http-server.ignore-patterns
                  # Micrometer Prometheus registry (simpleclient registry removed)
                  - org.openrewrite.java.ChangePackage:
                      oldPackageName: io.micrometer.prometheus
                      newPackageName: io.micrometer.prometheusmetrics
                      recursive: false
                  # Jakarta namespace migration
                  - org.openrewrite.java.ChangePackage:
                      oldPackageName: javax.inject
                      newPackageName: jakarta.inject
                      recursive: true
                  - org.openrewrite.java.ChangePackage:
                      oldPackageName: javax.enterprise
                      newPackageName: jakarta.enterprise
                      recursive: true
                  - org.openrewrite.java.ChangePackage:
                      oldPackageName: javax.ws.rs
                      newPackageName: jakarta.ws.rs
                      recursive: true
                """;
    }
}
