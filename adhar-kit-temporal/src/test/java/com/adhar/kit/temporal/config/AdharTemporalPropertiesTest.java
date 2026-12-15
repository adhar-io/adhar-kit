package com.adhar.kit.temporal.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The configurations a service must not start with, each refused by name. */
class AdharTemporalPropertiesTest {

    private static AdharTemporalProperties platform() {
        AdharTemporalProperties p = new AdharTemporalProperties();
        p.setTaskQueue("orders");
        p.getTls().setEnabled(true);
        p.getTls().setCaFile("/etc/adhar/temporal-ca/ca.crt");
        p.getOidc().setTokenUrl("http://keycloak/token");
        p.getOidc().setClientId("temporal-w-dev-orders");
        p.getOidc().setClientSecretFile("/etc/adhar/temporal-client/clientSecret");
        return p;
    }

    @Test
    void theComposedPlatformConfigurationIsUsable() {
        assertThat(platform().problems("dev")).isEmpty();
        assertThat(platform().authenticated()).isTrue();
    }

    @Test
    void aLaptopConfigurationIsUsable() {
        AdharTemporalProperties p = new AdharTemporalProperties();
        p.setTaskQueue("orders");

        assertThat(p.problems("default")).isEmpty();
        assertThat(p.authenticated()).isFalse();
    }

    @Test
    void aWorkerWithoutATaskQueueIsRefusedButAClientNeedsNone() {
        AdharTemporalProperties p = platform();
        p.setTaskQueue(" ");
        assertThat(p.problems("dev")).singleElement().asString().contains("adhar.temporal.task-queue");

        p.setMode(AdharTemporalProperties.Mode.CLIENT);
        assertThat(p.problems("dev")).isEmpty();
    }

    @Test
    void theInterpretersNamespaceIsRefused() {
        assertThat(platform().problems("dev.adhar")).singleElement().asString().contains("dev.adhar");
    }

    @Test
    void halfAnOidcClientIsRefused() {
        AdharTemporalProperties p = platform();
        p.getOidc().setClientSecretFile(null);

        assertThat(p.problems("dev")).singleElement().asString().contains("go together");
    }

    @Test
    void aServiceAccountAssertionStandsInForTheSecretClient() {
        AdharTemporalProperties p = platform();
        p.getOidc().setClientId(null);
        p.getOidc().setClientSecretFile(null);
        p.getOidc().setClientAssertionFile("/var/run/secrets/adhar/keycloak/token");
        assertThat(p.problems("dev")).isEmpty();
        assertThat(p.authenticated()).isTrue();

        p.getOidc().setClientId("temporal-w-dev-orders"); // half a fallback is still half a client
        assertThat(p.problems("dev")).singleElement().asString().contains("go together");

        p.getOidc().setClientSecretFile("/etc/adhar/temporal-client/clientSecret");
        assertThat(p.problems("dev")).isEmpty();
    }

    @Test
    void anAssertionWithoutATokenEndpointIsRefused() {
        AdharTemporalProperties p = new AdharTemporalProperties();
        p.getTls().setEnabled(true);
        p.getTls().setCaFile("/etc/adhar/temporal-ca/ca.crt");
        p.setTaskQueue("orders");
        p.getOidc().setClientAssertionFile("/var/run/secrets/adhar/keycloak/token");

        assertThat(p.problems("dev")).singleElement().asString().contains("go together");
    }

    @Test
    void anIssuerAloneIsEnoughForTheTokenEndpoint() {
        AdharTemporalProperties p = platform();
        p.getOidc().setTokenUrl(null);
        p.getOidc().setIssuer("http://keycloak/realms/adhar");

        assertThat(p.problems("dev")).isEmpty();
    }

    @Test
    void aTokenWithoutTlsIsRefused() {
        AdharTemporalProperties p = platform();
        p.getTls().setEnabled(false);

        assertThat(p.problems("dev")).singleElement().asString().contains("clear text");
    }

    @Test
    void tlsWithoutACaIsRefused() {
        AdharTemporalProperties p = platform();
        p.getTls().setCaFile("");

        assertThat(p.problems("dev")).singleElement().asString().contains("cannot be verified");
    }

    @Test
    void aNegativeShutdownTimeoutIsRefused() {
        AdharTemporalProperties p = platform();
        p.setShutdownTimeout(Duration.ofSeconds(-1));

        assertThat(p.problems("dev")).singleElement().asString().contains("shutdown-timeout");
    }

    @Test
    void validateFailsNamingEveryProblem() {
        AdharTemporalProperties p = platform();
        p.setTaskQueue(null);
        p.getTls().setEnabled(false);

        assertThatThrownBy(() -> p.validate("dev"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Temporal connection refused: ")
                .hasMessageContaining("task-queue")
                .hasMessageContaining("clear text");
    }

    @Test
    void searchAttributesFollowThePlatformConnectionUnlessSaid() {
        assertThat(platform().stampsSearchAttributes()).isTrue();
        assertThat(new AdharTemporalProperties().stampsSearchAttributes()).isFalse();

        AdharTemporalProperties laptop = new AdharTemporalProperties();
        laptop.getSearchAttributes().setEnabled(true);
        assertThat(laptop.stampsSearchAttributes()).isTrue();
    }
}
