package com.adhar.kit.temporal.auth;

import com.adhar.kit.temporal.config.AdharTemporalProperties;
import com.adhar.kit.temporal.support.FakeKeycloak;
import com.adhar.kit.temporal.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The service's token against a stand-in token endpoint: cached for its life, replaced a minute before its
 * own {@code exp} on the wall clock, the secret re-read on every refresh, and never echoed into an error.
 */
class ClientCredentialsSupplierTest {

    @TempDir
    Path dir;

    private FakeKeycloak keycloak;
    private Path secretFile;
    private final MutableClock clock = new MutableClock(Instant.now());

    @BeforeEach
    void start() throws Exception {
        keycloak = new FakeKeycloak().client("temporal-w-dev-orders", "s3cret-value", "dev:write");
        secretFile = dir.resolve("clientSecret");
        Files.writeString(secretFile, "s3cret-value\n");
    }

    @AfterEach
    void stop() {
        keycloak.close();
    }

    private ClientCredentialsSupplier supplier(String tokenUrl, String issuer) {
        AdharTemporalProperties.Oidc oidc = new AdharTemporalProperties.Oidc();
        oidc.setTokenUrl(tokenUrl);
        oidc.setIssuer(issuer);
        oidc.setClientId("temporal-w-dev-orders");
        oidc.setClientSecretFile(secretFile.toString());
        return new ClientCredentialsSupplier(oidc, HttpClient.newHttpClient(), clock);
    }

    private ClientCredentialsSupplier supplier() {
        return supplier(keycloak.tokenUrl(), null);
    }

    @Test
    void aTokenIsReusedUntilAMinuteBeforeItExpires() {
        ClientCredentialsSupplier tokens = supplier();

        String first = tokens.supply();
        clock.advance(Duration.ofSeconds(230));
        assertThat(tokens.supply()).isSameAs(first);
        assertThat(keycloak.tokensIssued()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(20)); // 250 s: inside the last minute of 300
        tokens.supply();
        assertThat(keycloak.tokensIssued()).isEqualTo(2);
    }

    @Test
    void theRefreshIsTimedOnTheTokensOwnExpiryNotOnWhenItWasFetched() {
        keycloak.lifetimeSeconds(120);
        ClientCredentialsSupplier tokens = supplier();
        tokens.supply();

        clock.advance(Duration.ofSeconds(61)); // inside the last minute of 120 s
        tokens.supply();

        assertThat(keycloak.tokensIssued()).isEqualTo(2);
    }

    @Test
    void theTokenCarriesTheServicesPermissionsAndAudience() {
        String token = supplier().supply();

        String claims = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        assertThat(claims).contains("\"aud\":\"temporal\"").contains("\"permissions\":[\"dev:write\"]");
        assertThat(ClientCredentialsSupplier.expiry(token)).isAfter(Instant.now());
    }

    @Test
    void theTokenEndpointIsDerivedFromTheIssuerWhenNotGiven() {
        AdharTemporalProperties.Oidc oidc = new AdharTemporalProperties.Oidc();
        oidc.setIssuer("http://keycloak.adhar-system.svc.cluster.local:8080/realms/adhar/");

        assertThat(oidc.effectiveTokenUrl())
                .isEqualTo("http://keycloak.adhar-system.svc.cluster.local:8080/realms/adhar/protocol/openid-connect/token");
        oidc.setTokenUrl("http://elsewhere/token");
        assertThat(oidc.effectiveTokenUrl()).isEqualTo("http://elsewhere/token");
    }

    @Test
    void aRotatedSecretIsReadOnTheNextRefresh() throws Exception {
        ClientCredentialsSupplier tokens = supplier();
        tokens.supply();

        keycloak.client("temporal-w-dev-orders", "rotated", "dev:write");
        Files.writeString(secretFile, "rotated");
        clock.advance(Duration.ofMinutes(10));

        assertThat(tokens.supply()).isNotBlank();
        assertThat(keycloak.tokensIssued()).isEqualTo(2);
    }

    @Test
    void aStillValidTokenIsServedWhileKeycloakIsAway() {
        ClientCredentialsSupplier tokens = supplier();
        String token = tokens.supply();
        keycloak.close();

        clock.advance(Duration.ofSeconds(250));
        assertThat(tokens.supply()).isSameAs(token);

        clock.advance(Duration.ofMinutes(5));
        assertThatThrownBy(tokens::supply).isInstanceOf(IllegalStateException.class).hasMessageContaining("cannot be reached");
    }

    @Test
    void aRefusalNamesTheClientAndTheOAuthErrorButNeverTheSecret() throws Exception {
        Files.writeString(secretFile, "wrong-secret");

        assertThatThrownBy(supplier()::supply)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the token endpoint answered 401 invalid_client for client temporal-w-dev-orders")
                .hasMessageNotContaining("wrong-secret");
    }

    @Test
    void aMissingSecretFileIsNamed() throws Exception {
        Files.delete(secretFile);

        assertThatThrownBy(supplier()::supply)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot read the Temporal client secret");
    }

    @Test
    void anOpaqueTokenHasNoExpiry() {
        assertThat(ClientCredentialsSupplier.expiry("not-a-jwt")).isNull();
        assertThat(ClientCredentialsSupplier.expiry("a.%%%.c")).isNull();
        assertThat(ClientCredentialsSupplier.expiry("a.e30.c")).isNull(); // {} has no exp
    }

    /* ── the ServiceAccount assertion (design 0029 T6-15) ── */

    private static final String SA_TOKEN = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzeXN0ZW06c2VydmljZWFjY291bnQ6ZGV2OnRlbXBvcmFsLXctb3JkZXJzIn0.sig";

    private ClientCredentialsSupplier assertionSupplier(Path assertionFile, boolean withSecret) {
        AdharTemporalProperties.Oidc oidc = new AdharTemporalProperties.Oidc();
        oidc.setTokenUrl(keycloak.tokenUrl());
        oidc.setClientAssertionFile(assertionFile.toString());
        if (withSecret) {
            oidc.setClientId("temporal-w-dev-orders");
            oidc.setClientSecretFile(secretFile.toString());
        }
        return new ClientCredentialsSupplier(oidc, HttpClient.newHttpClient(), clock);
    }

    @Test
    void theServiceAccountTokenAuthenticatesWithoutAClientIdOrSecret() throws Exception {
        keycloak.serviceAccountClient("temporal-w-dev.orders", SA_TOKEN, "dev:write");
        Path assertion = dir.resolve("token");
        Files.writeString(assertion, SA_TOKEN + "\n");

        String token = assertionSupplier(assertion, true).supply();

        assertThat(keycloak.assertionTokensIssued()).isEqualTo(1);
        assertThat(keycloak.tokensIssued()).as("the secret client was not used").isZero();
        String claims = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        assertThat(claims).contains("\"azp\":\"temporal-w-dev.orders\"").contains("\"permissions\":[\"dev:write\"]");
    }

    @Test
    void theAssertionAloneIsAWholeCredential() throws Exception {
        keycloak.serviceAccountClient("temporal-w-dev.orders", SA_TOKEN, "dev:write");
        Path assertion = dir.resolve("token");
        Files.writeString(assertion, SA_TOKEN);

        assertThat(assertionSupplier(assertion, false).supply()).isNotBlank();
        assertThat(keycloak.assertionTokensIssued()).isEqualTo(1);
    }

    @Test
    void theSecretClientIsTheFallbackUntilTheServiceAccountClientIsRegistered() throws Exception {
        Path assertion = dir.resolve("token");
        Files.writeString(assertion, SA_TOKEN);
        ClientCredentialsSupplier tokens = assertionSupplier(assertion, true);

        assertThat(tokens.supply()).isNotBlank(); // refused as an assertion: no such client yet
        assertThat(keycloak.tokensIssued()).isEqualTo(1);
        assertThat(keycloak.assertionTokensIssued()).isZero();

        keycloak.serviceAccountClient("temporal-w-dev.orders", SA_TOKEN, "dev:write");
        clock.advance(Duration.ofMinutes(10));
        tokens.supply();
        assertThat(keycloak.assertionTokensIssued()).as("the assertion is tried again on every refresh").isEqualTo(1);
        assertThat(keycloak.tokensIssued()).isEqualTo(1);
    }

    @Test
    void theSecretClientIsTheFallbackWhileTheTokenIsNotMountedYet() {
        assertThat(assertionSupplier(dir.resolve("not-there"), true).supply()).isNotBlank();
        assertThat(keycloak.tokensIssued()).isEqualTo(1);
    }

    @Test
    void aRenewedServiceAccountTokenIsReadOnTheNextRefresh() throws Exception {
        keycloak.serviceAccountClient("temporal-w-dev.orders", SA_TOKEN, "dev:write");
        Path assertion = dir.resolve("token");
        Files.writeString(assertion, SA_TOKEN);
        ClientCredentialsSupplier tokens = assertionSupplier(assertion, false);
        tokens.supply();

        keycloak.forgetServiceAccountClients();
        keycloak.serviceAccountClient("temporal-w-dev.orders", SA_TOKEN + "renewed", "dev:write");
        Files.writeString(assertion, SA_TOKEN + "renewed");
        clock.advance(Duration.ofMinutes(10));

        assertThat(tokens.supply()).isNotBlank();
        assertThat(keycloak.assertionTokensIssued()).isEqualTo(2);
    }

    @Test
    void aRefusedAssertionWithNoFallbackIsNamedButNeverEchoed() throws Exception {
        Path assertion = dir.resolve("token");
        Files.writeString(assertion, SA_TOKEN);

        assertThatThrownBy(assertionSupplier(assertion, false)::supply)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the token endpoint answered 401 invalid_client for the ServiceAccount " + assertion)
                .hasMessageNotContaining(SA_TOKEN);
        assertThatThrownBy(assertionSupplier(dir.resolve("not-there"), false)::supply)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot read the ServiceAccount token");
    }

    @Test
    void whenBothAreRefusedTheFailureCarriesBothReasons() throws Exception {
        Path assertion = dir.resolve("token");
        Files.writeString(assertion, SA_TOKEN);
        Files.writeString(secretFile, "wrong-secret");

        assertThatThrownBy(assertionSupplier(assertion, true)::supply)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the token endpoint answered 401 invalid_client for client temporal-w-dev-orders")
                .satisfies(e -> assertThat(e.getSuppressed()).singleElement().extracting(Throwable::getMessage)
                        .asString().contains("ServiceAccount").doesNotContain(SA_TOKEN));
    }
}
