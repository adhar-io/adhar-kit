package com.adhar.kit.temporal.auth;

import com.adhar.kit.temporal.config.AdharTemporalProperties;
import com.adhar.kit.temporal.support.TestPki;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.X509TrustManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** What the platform connection adds to the stubs the Temporal starter builds. */
class AdharTemporalAuthPluginTest {

    @TempDir
    Path dir;

    private static AdharTemporalProperties.Tls tls(boolean enabled, String serverName, String caFile) {
        AdharTemporalProperties.Tls tls = new AdharTemporalProperties.Tls();
        tls.setEnabled(enabled);
        tls.setServerName(serverName);
        tls.setCaFile(caFile);
        return tls;
    }

    private static WorkflowServiceStubsOptions apply(AdharTemporalAuthPlugin plugin) {
        WorkflowServiceStubsOptions.Builder builder = WorkflowServiceStubsOptions.newBuilder().setTarget("127.0.0.1:7233");
        plugin.configureServiceStubs(builder);
        return builder.build();
    }

    @Test
    void theTrustManagerTrustsExactlyThePlatformsCa() throws Exception {
        TestPki pki = TestPki.create(dir.resolve("pki"));

        X509TrustManager trust = AdharTemporalAuthPlugin.trustManager(pki.caFile());

        assertThat(trust.getAcceptedIssuers()).hasSize(1);
        assertThat(trust.getAcceptedIssuers()[0].getSubjectX500Principal().getName()).isEqualTo("CN=adhar-temporal-test-ca");
    }

    @Test
    void aFileWithoutACertificateIsRefused() throws Exception {
        Path empty = Files.writeString(dir.resolve("empty.crt"), "");

        assertThatThrownBy(() -> AdharTemporalAuthPlugin.trustManager(empty)).isInstanceOf(GeneralSecurityException.class);
    }

    @Test
    void onThePlatformTheStubsGetTlsTheServerNameAndTheToken() throws Exception {
        TestPki pki = TestPki.create(dir.resolve("pki"));

        WorkflowServiceStubsOptions options = apply(new AdharTemporalAuthPlugin(
                tls(true, TestPki.SERVER_NAME, pki.caFile().toString()), () -> "a-token"));

        assertThat(options.getSslContext()).isNotNull();
        assertThat(options.getEnableHttps()).isTrue();
        assertThat(options.getChannelInitializer()).isNotNull();
        assertThat(options.getGrpcMetadataProviders()).hasSize(1);
    }

    @Test
    void onALaptopHttpsIsExplicitlyOffAndNothingElseIsAdded() {
        WorkflowServiceStubsOptions options = apply(new AdharTemporalAuthPlugin(tls(false, null, null), null));

        // F-17: explicit, so nothing (an API key elsewhere) can switch it on by default.
        assertThat(options.getEnableHttps()).isFalse();
        assertThat(options.getSslContext()).isNull();
        assertThat(options.getGrpcMetadataProviders()).isNullOrEmpty();
    }

    @Test
    void httpsIsNeverSwitchedOnByTheTokenAlone() {
        // The SDK turns HTTPS on by default when it sees an API key; the kit decides it from ADHAR_TEMPORAL_TLS.
        WorkflowServiceStubsOptions options = apply(new AdharTemporalAuthPlugin(tls(false, null, null), () -> "a-token"));

        assertThat(options.getEnableHttps()).isFalse();
    }

    @Test
    void anUnreadableCaFailsWithItsPath() {
        AdharTemporalAuthPlugin plugin = new AdharTemporalAuthPlugin(tls(true, null, dir.resolve("missing.crt").toString()), null);

        assertThatThrownBy(() -> plugin.configureServiceStubs(WorkflowServiceStubsOptions.newBuilder()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing.crt");
    }

    @Test
    void theConnectionItselfIsLeftToTheNextPlugin() {
        WorkflowServiceStubs stubs = mock(WorkflowServiceStubs.class);
        AdharTemporalAuthPlugin plugin = new AdharTemporalAuthPlugin(tls(false, null, null), null);

        assertThat(plugin.getName()).isEqualTo(AdharTemporalAuthPlugin.NAME);
        assertThat(plugin.connectServiceClient(WorkflowServiceStubsOptions.newBuilder().build(), () -> stubs)).isSameAs(stubs);
    }
}
