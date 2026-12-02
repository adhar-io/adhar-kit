package com.adhar.kit.test.mock;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link MockRestServer}.
 *
 * <p>Uses Spring's {@link org.springframework.test.web.client.MockRestServiceServer}
 * under the hood which intercepts the {@link RestClient} - no real network calls are made.</p>
 *
 * @author Adhar Platform Team
 * @since 1.0.0
 */
@DisplayName("MockRestServer (mock package) Tests")
class MockRestServerTest {

    private RestClient restClient;
    private MockRestServer mockRestServer;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockRestServer = MockRestServer.create(builder);
        restClient = builder.build();
    }

    private String get(String url) {
        return restClient.get().uri(url).retrieve().body(String.class);
    }

    @Test
    @DisplayName("Should create MockRestServer for a RestClient builder")
    void testCreate() {
        assertNotNull(mockRestServer, "MockRestServer instance should not be null");
    }

    @Test
    @DisplayName("The deprecated RestTemplate overload still intercepts the template")
    @SuppressWarnings("removal")
    void testCreateForRestTemplate() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServer server = MockRestServer.create(restTemplate)
                .expectGet("http://example.com/legacy")
                .respondWithJson("http://example.com/legacy", "{}");

        assertEquals("{}", restTemplate.getForObject("http://example.com/legacy", String.class));
        server.verify();
    }

    @Test
    @DisplayName("Should stub a GET request and respond with JSON")
    void testExpectGetRespondWithJson() {
        mockRestServer
                .expectGet("http://example.com/users/1")
                .respondWithJson("http://example.com/users/1", "{\"id\":1,\"name\":\"John\"}");

        String body = get("http://example.com/users/1");

        assertEquals("{\"id\":1,\"name\":\"John\"}", body);
        mockRestServer.verify();
    }

    @Test
    @DisplayName("Should stub a POST request and respond with a status")
    void testExpectPostRespondWithStatus() {
        mockRestServer
                .expectPost("http://example.com/users")
                .respondWith("http://example.com/users", HttpStatus.CREATED);

        ResponseEntity<String> response = restClient.post().uri("http://example.com/users")
                .body("{}").retrieve().toEntity(String.class);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        mockRestServer.verify();
    }

    @Test
    @DisplayName("Should stub a PUT request")
    void testExpectPut() {
        mockRestServer
                .expectPut("http://example.com/users/1")
                .respondWith("http://example.com/users/1", HttpStatus.OK);

        assertDoesNotThrow(() ->
                restClient.put().uri("http://example.com/users/1").body("{}").retrieve().toBodilessEntity());
        mockRestServer.verify();
    }

    @Test
    @DisplayName("Should stub a DELETE request")
    void testExpectDelete() {
        mockRestServer
                .expectDelete("http://example.com/users/1")
                .respondWith("http://example.com/users/1", HttpStatus.NO_CONTENT);

        assertDoesNotThrow(() ->
                restClient.delete().uri("http://example.com/users/1").retrieve().toBodilessEntity());
        mockRestServer.verify();
    }

    @Test
    @DisplayName("Should respond with an error status and message body")
    void testRespondWithError() {
        mockRestServer
                .expectGet("http://example.com/fail")
                .respondWithError("http://example.com/fail", HttpStatus.INTERNAL_SERVER_ERROR, "boom");

        HttpServerErrorException ex = assertThrows(HttpServerErrorException.class,
                () -> get("http://example.com/fail"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatusCode());
        assertEquals("boom", ex.getResponseBodyAsString());
        mockRestServer.verify();
    }

    @Test
    @DisplayName("respondWithJson should be a no-op for an unknown URL")
    void testRespondWithJsonUnknownUrl() {
        // No expectation registered for this URL -> the lookup returns null and nothing happens
        MockRestServer result = mockRestServer.respondWithJson("http://unknown", "{}");
        assertSame(mockRestServer, result, "Should return the same instance for fluent chaining");
    }

    @Test
    @DisplayName("respondWith should be a no-op for an unknown URL")
    void testRespondWithUnknownUrl() {
        MockRestServer result = mockRestServer.respondWith("http://unknown", HttpStatus.OK);
        assertSame(mockRestServer, result);
    }

    @Test
    @DisplayName("respondWithError should be a no-op for an unknown URL")
    void testRespondWithErrorUnknownUrl() {
        MockRestServer result =
                mockRestServer.respondWithError("http://unknown", HttpStatus.BAD_REQUEST, "msg");
        assertSame(mockRestServer, result);
    }

    @Test
    @DisplayName("Should reset expectations and clear the server")
    void testReset() {
        mockRestServer
                .expectGet("http://example.com/users/1")
                .respondWithJson("http://example.com/users/1", "{}");

        mockRestServer.reset();

        // After reset, re-registering and responding should still work cleanly
        mockRestServer
                .expectGet("http://example.com/users/2")
                .respondWithJson("http://example.com/users/2", "{\"id\":2}");

        String body = get("http://example.com/users/2");
        assertEquals("{\"id\":2}", body);
        mockRestServer.verify();
    }

    @Test
    @DisplayName("verify should fail when an expected request was not made")
    void testVerifyFailsForUnmetExpectation() {
        mockRestServer
                .expectGet("http://example.com/never-called")
                .respondWithJson("http://example.com/never-called", "{}");

        assertThrows(AssertionError.class, () -> mockRestServer.verify(),
                "verify should fail when an expectation is not satisfied");
    }
}
