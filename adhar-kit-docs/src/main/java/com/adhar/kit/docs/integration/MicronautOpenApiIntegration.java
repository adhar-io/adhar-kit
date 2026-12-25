package com.adhar.kit.docs.integration;

import com.adhar.kit.docs.annotation.EnableOpenApiDocs;
import com.adhar.kit.docs.config.AdharOpenApiConfig;
import io.swagger.v3.core.util.Yaml;
import io.swagger.v3.core.util.Yaml31;
import io.swagger.v3.oas.models.OpenAPI;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Micronaut integration for adhar-kit's OpenAPI documentation, through Micronaut OpenAPI
 * ({@code micronaut-openapi}): its annotation processor writes the document to
 * {@code META-INF/swagger/<title>-<version>.yml} at compile time, and this class reads it back
 * and applies the kit's info, servers and security schemes ({@link OpenApiOverlay}) to it.
 *
 * <p>Serve the merged document from a controller, with the settings from Micronaut's
 * {@code Environment}:</p>
 * <pre>{@code
 * @Controller("/openapi")
 * public class OpenApiController {
 *     private final String spec;
 *
 *     OpenApiController(Environment env) {
 *         spec = MicronautOpenApiIntegration.mergedOpenApiYaml(
 *                 getClass().getClassLoader(),
 *                 key -> env.getProperty(key, String.class).orElse(null));
 *     }
 *
 *     @Get(produces = "application/yaml")
 *     String spec() { return spec; }
 * }
 * }</pre>
 * <pre>
 * adhar:
 *   docs:
 *     title: Order Service API
 *     version: 1.0.0
 *     security:
 *       jwt-enabled: true
 * </pre>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public final class MicronautOpenApiIntegration {

    /** Where Micronaut OpenAPI writes the generated document. */
    public static final String SPEC_DIRECTORY = "META-INF/swagger";

    private MicronautOpenApiIntegration() {
    }

    /**
     * The generated document with the kit's settings applied.
     *
     * @param classLoader where the generated document is
     * @param settings    returns a configuration value ({@code adhar.docs.*}) or {@code null}
     * @return the merged document
     * @throws IllegalStateException when Micronaut OpenAPI generated no document
     */
    public static OpenAPI mergedOpenApi(ClassLoader classLoader, Function<String, String> settings) {
        return mergedOpenApi(classLoader, generatedSpec(classLoader), settings);
    }

    /**
     * {@link #mergedOpenApi(ClassLoader, Function)} for a named document, for an application that
     * generates several (OpenAPI groups or versions).
     *
     * @param classLoader  where the generated document is
     * @param resourceName its resource name, e.g. {@code META-INF/swagger/orders-1.0.yml}
     * @param settings     returns a configuration value or {@code null}
     * @return the merged document
     */
    public static OpenAPI mergedOpenApi(ClassLoader classLoader, String resourceName,
                                        Function<String, String> settings) {
        String yaml = read(classLoader, resourceName);
        OpenAPI generated = parse(yaml, isOpenApi31(yaml) ? Yaml31.class : Yaml.class, resourceName);
        return OpenApiOverlay.applyTo(generated, OpenApiOverlay.fromSettings(settings));
    }

    /**
     * {@link #mergedOpenApi(ClassLoader, Function)} as YAML, in the OpenAPI version the document
     * was generated in.
     *
     * @param classLoader where the generated document is
     * @param settings    returns a configuration value or {@code null}
     * @return the merged document as YAML
     */
    public static String mergedOpenApiYaml(ClassLoader classLoader, Function<String, String> settings) {
        OpenAPI merged = mergedOpenApi(classLoader, settings);
        return merged.getOpenapi() != null && merged.getOpenapi().startsWith("3.1")
                ? Yaml31.pretty(merged) : Yaml.pretty(merged);
    }

    /**
     * The overlay for an application class carrying {@link EnableOpenApiDocs}, with the settings
     * applied over it, for {@link OpenApiOverlay#applyTo}.
     *
     * @param applicationClass the annotated class
     * @param settings         returns a configuration value or {@code null}
     * @return the overlay; {@code null} when {@code adhar.docs.enabled=false}
     */
    public static OpenAPI overlayFor(Class<?> applicationClass, Function<String, String> settings) {
        return OpenApiOverlay.forApplication(applicationClass, settings);
    }

    /**
     * The resource name of the document Micronaut OpenAPI generated: the first {@code .yml} /
     * {@code .yaml} file directly under {@value #SPEC_DIRECTORY}, by name. The directory is looked
     * up as a resource, so a jar built without directory entries (some shading setups) needs the
     * document named: {@link #mergedOpenApi(ClassLoader, String, Function)}.
     *
     * @param classLoader where to look
     * @return the resource name
     * @throws IllegalStateException when there is none
     */
    public static String generatedSpec(ClassLoader classLoader) {
        Objects.requireNonNull(classLoader, "classLoader");
        TreeSet<String> names = new TreeSet<>();
        try {
            Enumeration<URL> directories = classLoader.getResources(SPEC_DIRECTORY);
            while (directories.hasMoreElements()) {
                names.addAll(specsIn(directories.nextElement()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list " + SPEC_DIRECTORY, e);
        }
        if (names.isEmpty()) {
            throw new IllegalStateException("No OpenAPI document under " + SPEC_DIRECTORY
                    + ": add micronaut-openapi to the annotation processors and annotate the application"
                    + " with @OpenAPIDefinition");
        }
        return names.first();
    }

    private static List<String> specsIn(URL directory) throws IOException {
        if ("file".equals(directory.getProtocol())) {
            try (Stream<Path> files = Files.list(Path.of(directory.toURI()))) {
                return files.map(path -> path.getFileName().toString())
                        .filter(MicronautOpenApiIntegration::isYaml)
                        .map(name -> SPEC_DIRECTORY + "/" + name)
                        .toList();
            } catch (URISyntaxException e) {
                throw new IOException(e);
            }
        }
        URLConnection connection = directory.openConnection();
        if (connection instanceof JarURLConnection jar) {
            jar.setUseCaches(false);
            try (JarFile file = jar.getJarFile()) {
                return file.stream().map(JarEntry::getName)
                        .filter(name -> name.startsWith(SPEC_DIRECTORY + "/"))
                        .filter(name -> name.indexOf('/', SPEC_DIRECTORY.length() + 1) < 0)
                        .filter(MicronautOpenApiIntegration::isYaml)
                        .toList();
            }
        }
        return List.of();
    }

    /**
     * Reads with swagger-core's own YAML mapper, called reflectively: micronaut-platform manages
     * swagger-core 2.2, whose {@code mapper()} returns a Jackson 2 {@code ObjectMapper}, while
     * this module is built against swagger-core 3, where it returns a Jackson 3 one. Both have
     * {@code readValue(String, Class)}; a direct call compiled against one fails with
     * {@code NoSuchMethodError} on the other.
     */
    private static OpenAPI parse(String yaml, Class<?> swaggerYaml, String resourceName) {
        try {
            Object mapper = swaggerYaml.getMethod("mapper").invoke(null);
            Method readValue = mapper.getClass().getMethod("readValue", String.class, Class.class);
            return (OpenAPI) readValue.invoke(mapper, yaml, OpenAPI.class);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("Cannot parse " + resourceName + ": " + e.getCause().getMessage(),
                    e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unsupported swagger-core on the classpath", e);
        }
    }

    private static boolean isYaml(String name) {
        return name.endsWith(".yml") || name.endsWith(".yaml");
    }

    private static boolean isOpenApi31(String yaml) {
        return yaml.lines().map(String::trim)
                .anyMatch(line -> line.matches("^openapi:\\s*[\"']?3\\.1.*"));
    }

    private static String read(ClassLoader classLoader, String resourceName) {
        try (InputStream in = classLoader.getResourceAsStream(resourceName)) {
            if (in == null) {
                throw new IllegalStateException("No OpenAPI document " + resourceName);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + resourceName, e);
        }
    }

    /**
     * Builder for a complete swagger-core document, for code that assembles one itself.
     *
     * @return a builder
     */
    public static AdharOpenApiConfig.Builder createOpenAPI() {
        return AdharOpenApiConfig.builder();
    }
}
