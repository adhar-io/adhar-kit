package com.adhar.kit.it.micronaut;

import com.adhar.kit.docs.integration.MicronautOpenApiIntegration;
import com.adhar.kit.starter.AdharFacade;
import io.micronaut.context.ApplicationContext;
import io.swagger.v3.oas.models.OpenAPI;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * adhar-kit-docs on Micronaut: the document micronaut-openapi generated for {@link OrderController}
 * at compile time, merged with the {@code adhar.docs.*} settings from the Micronaut environment.
 */
class MicronautOpenApiTest {

    @Test
    void theGeneratedDocumentIsMergedWithTheEnvironmentsSettings() {
        try (ApplicationContext context = ApplicationContext.builder()
                .properties(Map.of(
                        "adhar.docs.title", "Order Service API",
                        "adhar.docs.security.jwt-enabled", "true"))
                .start()) {
            ClassLoader loader = getClass().getClassLoader();
            assertThat(MicronautOpenApiIntegration.generatedSpec(loader)).startsWith("META-INF/swagger/orders-service");

            OpenAPI merged = MicronautOpenApiIntegration.mergedOpenApi(loader,
                    key -> context.getEnvironment().getProperty(key, String.class).orElse(null));

            assertThat(merged.getInfo().getTitle()).isEqualTo("Order Service API");
            assertThat(merged.getInfo().getVersion()).isEqualTo("1.4");
            assertThat(merged.getPaths()).containsKey("/orders/{id}");
            assertThat(merged.getComponents().getSecuritySchemes()).containsKey("bearerAuth");

            OrderController controller = context.getBean(OrderController.class);
            assertThat(controller.place("8")).isEqualTo("placed 8");
            assertThat(context.getBean(AdharFacade.class)).isSameAs(AdharFacade.getInstance());
        }
    }
}
