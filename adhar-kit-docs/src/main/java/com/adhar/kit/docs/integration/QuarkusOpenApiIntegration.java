package com.adhar.kit.docs.integration;

import com.adhar.kit.docs.annotation.EnableOpenApiDocs;
import com.adhar.kit.docs.config.AdharOpenApiConfig;
import io.swagger.v3.oas.models.OpenAPI;

import java.util.function.Function;

/**
 * Quarkus integration for adhar-kit's OpenAPI documentation, through SmallRye OpenAPI
 * ({@code quarkus-smallrye-openapi}): Quarkus generates the document from the JAX-RS resources and
 * {@link AdharOasFilter} adds the kit's info, servers and security schemes to it before it is
 * served at {@code /q/openapi}. The same filter works on Helidon MP.
 *
 * <p><b>With configuration</b> ({@code application.properties}):</p>
 * <pre>
 * mp.openapi.filter=com.adhar.kit.docs.integration.AdharOasFilter
 * adhar.docs.title=Order Service API
 * adhar.docs.version=1.0.0
 * adhar.docs.security.jwt-enabled=true
 * </pre>
 *
 * <p><b>With {@link EnableOpenApiDocs}</b>: a filter of the application's own, which Quarkus
 * discovers through its {@code @OpenApiFilter} annotation (configuration still wins over the
 * annotation):</p>
 * <pre>{@code
 * @EnableOpenApiDocs(title = "Order Service API", version = "1.0.0", enableJwtSecurity = true)
 * public class ApiApplication extends Application {}
 *
 * @OpenApiFilter
 * public class DocsFilter extends AdharOasFilter {
 *     public DocsFilter() {
 *         super(QuarkusOpenApiIntegration.overlayFor(ApiApplication.class));
 *     }
 * }
 * }</pre>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public final class QuarkusOpenApiIntegration {

    /** The MicroProfile OpenAPI property that names a filter class. */
    public static final String FILTER_PROPERTY = "mp.openapi.filter";

    /** The value to give {@link #FILTER_PROPERTY}. */
    public static final String FILTER_CLASS = AdharOasFilter.class.getName();

    private QuarkusOpenApiIntegration() {
    }

    /**
     * The overlay for an application class: its {@link EnableOpenApiDocs} (if any), with the
     * {@code adhar.docs.*} settings from MicroProfile Config applied over it.
     *
     * @param applicationClass the class carrying {@code @EnableOpenApiDocs}
     * @return the overlay to give {@link AdharOasFilter#AdharOasFilter(OpenAPI)}
     */
    public static OpenAPI overlayFor(Class<?> applicationClass) {
        return overlayFor(applicationClass, microProfileConfig());
    }

    /**
     * {@link #overlayFor(Class)} with the settings from the given lookup.
     *
     * @param applicationClass the class carrying {@code @EnableOpenApiDocs}
     * @param settings         returns a configuration value or {@code null}
     * @return the overlay; {@code null} when {@code adhar.docs.enabled=false}
     */
    public static OpenAPI overlayFor(Class<?> applicationClass, Function<String, String> settings) {
        return OpenApiOverlay.forApplication(applicationClass, settings);
    }

    private static Function<String, String> microProfileConfig() {
        org.eclipse.microprofile.config.Config config = org.eclipse.microprofile.config.ConfigProvider.getConfig();
        return key -> config.getOptionalValue(key, String.class).orElse(null);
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
