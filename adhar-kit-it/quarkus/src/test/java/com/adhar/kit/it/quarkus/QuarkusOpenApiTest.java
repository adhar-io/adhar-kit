package com.adhar.kit.it.quarkus;

import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * adhar-kit-docs on Quarkus: quarkus-smallrye-openapi generates the document from the JAX-RS
 * resources and runs {@code AdharOasFilter} (named by {@code mp.openapi.filter}) over it.
 */
@QuarkusTest
class QuarkusOpenApiTest {

    @TestHTTPResource("/")
    URL root;

    private String get(String path) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create(root.toString()).resolve(path)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("GET %s", path).isEqualTo(200);
            return response.body();
        }
    }

    @Test
    void theServedDocumentCarriesTheKitSettingsAndTheGeneratedPaths() throws Exception {
        String document = get("q/openapi");

        assertThat(document).contains("title: Order Service API");
        assertThat(document).contains("/orders/{id}");
        assertThat(document).contains("bearerAuth").contains("bearerFormat: JWT");
    }

    @Test
    void theResourceServesThroughTheFacade() throws Exception {
        assertThat(get("orders/5")).isEqualTo("placed 5");
    }
}
