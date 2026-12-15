package com.adhar.kit.temporal.auth;

import com.adhar.kit.temporal.config.AdharTemporalProperties;
import io.temporal.authorization.AuthorizationTokenSupplier;
import io.temporal.serviceclient.SimpleSslContextBuilder;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.serviceclient.WorkflowServiceStubsPlugin;
import lombok.extern.slf4j.Slf4j;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Collection;
import java.util.function.Supplier;

/**
 * Applies the platform's connection to the stubs the Temporal starter builds (a {@link WorkflowServiceStubsPlugin},
 * so it runs after every {@code TemporalOptionsCustomizer}): TLS verified against the platform's Temporal CA
 * and the server name its certificate carries, and the service's Keycloak token as
 * {@code authorization: Bearer} on every call. {@code enableHttps} is set explicitly either way (F-17). On a
 * laptop - nothing configured - it leaves the plaintext connection to the development server alone.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Slf4j
public final class AdharTemporalAuthPlugin implements WorkflowServiceStubsPlugin {

    /** The plugin's name, for the SDK's duplicate detection. */
    public static final String NAME = "io.adhar.temporal-auth";

    private final AdharTemporalProperties.Tls tls;
    private final AuthorizationTokenSupplier tokens;

    /**
     * @param tls    TLS to the frontend
     * @param tokens the bearer token, or null when the service does not authenticate (development server)
     */
    public AdharTemporalAuthPlugin(AdharTemporalProperties.Tls tls, AuthorizationTokenSupplier tokens) {
        this.tls = tls;
        this.tokens = tokens;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public void configureServiceStubs(WorkflowServiceStubsOptions.Builder builder) {
        builder.setEnableHttps(tls.isEnabled());
        if (tls.isEnabled()) {
            try {
                builder.setSslContext(SimpleSslContextBuilder.noKeyOrCertChain()
                        .setTrustManager(trustManager(Path.of(tls.getCaFile())))
                        .build());
            } catch (IOException | GeneralSecurityException e) {
                throw new IllegalStateException("cannot build TLS to Temporal from " + tls.getCaFile() + ": " + e.getMessage(), e);
            }
            String serverName = tls.getServerName();
            if (serverName != null && !serverName.isBlank()) {
                builder.setChannelInitializer(channel -> channel.overrideAuthority(serverName));
            }
        }
        if (tokens != null) {
            builder.addApiKey(tokens);
        }
        if (!tls.isEnabled() && tokens == null) {
            log.warn("Temporal: plaintext and unauthenticated - local development only (no ADHAR_TEMPORAL_* environment)");
        }
    }

    @Override
    public WorkflowServiceStubs connectServiceClient(WorkflowServiceStubsOptions options, Supplier<WorkflowServiceStubs> next) {
        return next.get();
    }

    /**
     * @param caFile a PEM bundle
     * @return a trust manager that trusts exactly the certificates in {@code caFile}
     * @throws IOException              the file cannot be read
     * @throws GeneralSecurityException it holds no certificate
     */
    public static X509TrustManager trustManager(Path caFile) throws IOException, GeneralSecurityException {
        Collection<? extends Certificate> certificates;
        try (InputStream in = Files.newInputStream(caFile)) {
            certificates = CertificateFactory.getInstance("X.509").generateCertificates(in);
        }
        if (certificates.isEmpty()) {
            throw new GeneralSecurityException(caFile + " holds no certificate");
        }
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        int i = 0;
        for (Certificate c : certificates) {
            store.setCertificateEntry("temporal-ca-" + i++, c);
        }
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        for (var tm : factory.getTrustManagers()) {
            if (tm instanceof X509TrustManager x509) {
                return x509;
            }
        }
        throw new GeneralSecurityException("no X.509 trust manager available");
    }
}
