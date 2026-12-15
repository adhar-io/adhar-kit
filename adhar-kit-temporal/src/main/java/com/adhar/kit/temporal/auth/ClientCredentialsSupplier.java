package com.adhar.kit.temporal.auth;

import com.adhar.kit.temporal.config.AdharTemporalProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.authorization.AuthorizationTokenSupplier;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * The service's bearer token for Temporal: an OAuth 2 client_credentials token from the platform's Keycloak
 * for the service's own client. Its {@code permissions} claim ({@code <namespace>:write}) and audience
 * ({@code temporal}) are what the platform's Temporal authorises every call on.
 *
 * <p>Two ways to authenticate as that client, tried in this order (design 0029 T6-15):</p>
 * <ol>
 *   <li>the worker's Kubernetes ServiceAccount token ({@code adhar.temporal.oidc.client-assertion-file}, a
 *   projected token whose audience is the realm), sent as a jwt-bearer {@code client_assertion} WITHOUT a
 *   client id: Keycloak finds the client {@code temporal-w-<ns>.<worker>} by the token's issuer and subject,
 *   so there is no secret to hold, leak or rotate;</li>
 *   <li>the client secret ({@code client-id} + {@code client-secret-file}) of {@code temporal-w-<ns>-<worker>}
 *   — on its own, or as the FALLBACK when the assertion file is not there yet or Keycloak refuses it (the
 *   platform has not registered the ServiceAccount client yet).</li>
 * </ol>
 *
 * <p>Tokens live five minutes (design 0029 D-21). One is cached and replaced
 * {@code adhar.temporal.oidc.refresh-before-expiry} (60 s) before the {@code exp} it carries, compared on the
 * WALL clock: the server checks {@code exp} against its own wall clock, and a cache timed on a monotonic
 * clock kept serving an expired token after the host was suspended (the platform interpreter's live finding,
 * 2026-12-03). If Keycloak cannot be reached when a refresh is due, a token that has not yet expired is
 * served.</p>
 *
 * <p>The client secret and the ServiceAccount token are re-read from their files on every refresh, so a rotated
 * secret or a renewed token (the kubelet replaces a projected token well before it expires) is picked up
 * without a restart. Neither credential nor a response body is ever logged or put in an exception message.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public final class ClientCredentialsSupplier implements AuthorizationTokenSupplier {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String JWT_BEARER = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

    private final URI tokenUrl;
    private final String clientId;
    private final Path clientSecretFile;
    private final Path clientAssertionFile;
    private final Duration refreshBeforeExpiry;
    private final HttpClient http;
    private final Clock clock;

    private String token;
    private Instant expiresAt = Instant.EPOCH;
    private Instant refreshAt = Instant.EPOCH;

    /**
     * @param oidc the client (a token endpoint and the assertion file, or the client id and secret file, or both)
     */
    public ClientCredentialsSupplier(AdharTemporalProperties.Oidc oidc) {
        this(oidc, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(), Clock.systemUTC());
    }

    /**
     * @param oidc  the client
     * @param http  the HTTP client
     * @param clock the wall clock the token's {@code exp} is compared on
     */
    public ClientCredentialsSupplier(AdharTemporalProperties.Oidc oidc, HttpClient http, Clock clock) {
        this.tokenUrl = URI.create(oidc.effectiveTokenUrl());
        this.clientId = oidc.getClientId();
        this.clientSecretFile = present(oidc.getClientSecretFile()) ? Path.of(oidc.getClientSecretFile()) : null;
        this.clientAssertionFile = present(oidc.getClientAssertionFile()) ? Path.of(oidc.getClientAssertionFile()) : null;
        this.refreshBeforeExpiry = oidc.getRefreshBeforeExpiry();
        this.http = http;
        this.clock = clock;
    }

    @Override
    public synchronized String supply() {
        Instant now = clock.instant();
        if (token != null && now.isBefore(refreshAt)) {
            return token;
        }
        try {
            fetch(now);
        } catch (RuntimeException e) {
            if (token != null && now.isBefore(expiresAt)) {
                return token; // Keycloak is briefly away; this one is still valid
            }
            throw e;
        }
        return token;
    }

    private void fetch(Instant now) {
        IllegalStateException refused = null;
        if (clientAssertionFile != null) {
            String assertion = readIfPresent(clientAssertionFile);
            if (assertion != null) {
                try {
                    request(now, "grant_type=client_credentials&client_assertion_type=" + encode(JWT_BEARER)
                            + "&client_assertion=" + encode(assertion), "the ServiceAccount " + clientAssertionFile);
                    return;
                } catch (IllegalStateException e) {
                    if (clientSecretFile == null) {
                        throw e;
                    }
                    refused = e; // not registered yet, or Keycloak away: the secret client is the fallback
                }
            } else if (clientSecretFile == null) {
                throw new IllegalStateException("cannot read the ServiceAccount token at " + clientAssertionFile);
            }
        }
        String secret;
        try {
            secret = Files.readString(clientSecretFile).strip();
        } catch (IOException e) {
            IllegalStateException failure = new IllegalStateException("cannot read the Temporal client secret at " + clientSecretFile, e);
            if (refused != null) {
                failure.addSuppressed(refused);
            }
            throw failure;
        }
        try {
            request(now, "grant_type=client_credentials&client_id=" + encode(clientId) + "&client_secret=" + encode(secret),
                    "client " + clientId);
        } catch (IllegalStateException e) {
            if (refused != null) {
                e.addSuppressed(refused);
            }
            throw e;
        }
    }

    private void request(Instant now, String form, String credential) {
        HttpRequest request = HttpRequest.newBuilder(tokenUrl)
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException("the token endpoint " + tokenUrl + " cannot be reached: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while fetching a Temporal token", e);
        }
        JsonNode body = parse(response.body());
        String accessToken = body.path("access_token").asText("");
        if (response.statusCode() != 200 || accessToken.isEmpty()) {
            // The OAuth error code only: the body may echo what was sent.
            throw new IllegalStateException("the token endpoint answered " + response.statusCode()
                    + " " + body.path("error").asText("") + " for " + credential);
        }
        Instant exp = expiry(accessToken);
        if (exp == null) {
            long lifetime = Math.max(body.path("expires_in").asLong(0), 120);
            exp = now.plusSeconds(lifetime);
        }
        token = accessToken;
        expiresAt = exp;
        refreshAt = exp.minus(refreshBeforeExpiry);
    }

    /** @return the file's content, stripped, or null when it is missing, unreadable or blank */
    private static String readIfPresent(Path file) {
        try {
            String content = Files.readString(file).strip();
            return content.isEmpty() ? null : content;
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * @param jwt a compact JWT
     * @return the {@code exp} it carries (read, not verified: it is the service's own token), or null
     */
    static Instant expiry(String jwt) {
        String[] parts = jwt.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        try {
            JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
            long exp = claims.path("exp").asLong(0);
            return exp > 0 ? Instant.ofEpochSecond(exp) : null;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static JsonNode parse(String body) {
        try {
            return JSON.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (IOException e) {
            return JSON.createObjectNode();
        }
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
