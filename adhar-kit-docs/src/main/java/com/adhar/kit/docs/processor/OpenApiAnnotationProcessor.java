package com.adhar.kit.docs.processor;

import com.adhar.kit.docs.annotation.EnableOpenApiDocs;
import com.adhar.kit.docs.config.AdharOpenApiConfig;
import com.adhar.kit.docs.config.OpenApiProperties;
import io.swagger.v3.oas.models.OpenAPI;
import lombok.extern.slf4j.Slf4j;

/**
 * Annotation processor for @EnableOpenApiDocs.
 *
 * <p>Processes the annotation and creates OpenAPI configuration automatically.</p>
 *
 * <p><b>Framework detection</b>: {@link #detectFramework()} defers to adhar-kit-commons'
 * {@code FrameworkDetector}.</p>
 *
 * <p><b>Usage:</b></p>
 * <pre>{@code
 * @SpringBootApplication
 * @EnableOpenApiDocs(title = "My API", version = "1.0.0")
 * public class Application {
 *     public static void main(String[] args) {
 *         SpringApplication.run(Application.class, args);
 *     }
 * }
 * }</pre>
 *
 * @author Adhar Platform Team
 * @since 1.0.0
 */
@Slf4j
public class OpenApiAnnotationProcessor {

    /**
     * Processes @EnableOpenApiDocs annotation.
     *
     * @param annotation the annotation instance
     * @param targetClass the annotated class
     * @return configured OpenAPI instance
     */
    public static OpenAPI processAnnotation(EnableOpenApiDocs annotation, Class<?> targetClass) {
        log.info("Processing @EnableOpenApiDocs on class: {}", targetClass.getName());

        // Create properties from annotation
        OpenApiProperties properties = createPropertiesFromAnnotation(annotation, targetClass);

        // Build OpenAPI configuration
        AdharOpenApiConfig.Builder builder = AdharOpenApiConfig.builder()
            .title(annotation.title())
            .version(annotation.version());

        if (!annotation.description().isEmpty()) {
            builder.description(annotation.description());
        }

        // Add security if enabled
        if (annotation.enableJwtSecurity()) {
            builder.withJwtSecurity();
        }

        if (annotation.enableApiKeySecurity()) {
            builder.withApiKeySecurity("X-API-KEY");
        }

        OpenAPI openAPI = builder.build();

        log.info("OpenAPI configuration created: {} v{}", annotation.title(), annotation.version());

        return openAPI;
    }

    /**
     * Creates properties from annotation.
     */
    private static OpenApiProperties createPropertiesFromAnnotation(
            EnableOpenApiDocs annotation,
            Class<?> targetClass) {

        OpenApiProperties properties = new OpenApiProperties();
        properties.setEnabled(true);

        // API info
        properties.getInfo().setTitle(annotation.title());
        properties.getInfo().setVersion(annotation.version());
        properties.getInfo().setDescription(annotation.description());

        // Security
        properties.getSecurity().setEnabled(true);
        properties.getSecurity().setJwtEnabled(annotation.enableJwtSecurity());
        properties.getSecurity().setApiKeyEnabled(annotation.enableApiKeySecurity());

        // Packages to scan
        if (annotation.packagesToScan().length > 0) {
            for (String pkg : annotation.packagesToScan()) {
                properties.getPaths().getPackagesToScan().add(pkg);
            }
        } else {
            // Auto-detect package from target class
            String basePackage = targetClass.getPackage().getName();
            properties.getPaths().getPackagesToScan().add(basePackage);
        }

        return properties;
    }

    /**
     * The framework running the application, as {@code FrameworkDetector} (adhar-kit-commons)
     * reports it: Spring Boot only when a SpringApplication started, since this module puts Spring
     * Boot jars on every classpath through springdoc. Without adhar-kit-commons, Quarkus or
     * Micronaut on the classpath, else {@code UNKNOWN}.
     *
     * @return SPRING_BOOT, QUARKUS, MICRONAUT, or UNKNOWN (any other runtime included)
     */
    public static Framework detectFramework() {
        try {
            Class.forName("com.adhar.kit.commons.framework.FrameworkDetector", false,
                    OpenApiAnnotationProcessor.class.getClassLoader());
            return switch (com.adhar.kit.commons.framework.FrameworkDetector.detect()) {
                case SPRING_BOOT -> Framework.SPRING_BOOT;
                case QUARKUS -> Framework.QUARKUS;
                case MICRONAUT -> Framework.MICRONAUT;
                default -> Framework.UNKNOWN;
            };
        } catch (ClassNotFoundException | LinkageError e) {
            if (isPresent("io.quarkus.runtime.Quarkus")) {
                return Framework.QUARKUS;
            }
            return isPresent("io.micronaut.runtime.Micronaut") ? Framework.MICRONAUT : Framework.UNKNOWN;
        }
    }

    private static boolean isPresent(String className) {
        try {
            Class.forName(className, false, OpenApiAnnotationProcessor.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Framework enumeration.
     */
    public enum Framework {
        SPRING_BOOT,
        QUARKUS,
        MICRONAUT,
        UNKNOWN
    }
}

