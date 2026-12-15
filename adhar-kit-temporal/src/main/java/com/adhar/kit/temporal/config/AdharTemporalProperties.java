package com.adhar.kit.temporal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * How a service reaches the platform's Temporal ({@code adhar.temporal.*}). On the platform every value
 * comes from the {@code ADHAR_TEMPORAL_*} variables of ConfigMap {@code <app>-temporal}, which the
 * {@code DurableWorker} composes and the Deployment envFroms (design 0029 §6.5, §10.2);
 * {@link TemporalEnvironmentPostProcessor} maps them here. Empty on a laptop, where the service talks to
 * the local development server in plaintext.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@ConfigurationProperties(prefix = "adhar.temporal")
public class AdharTemporalProperties {

    /** The DurableWorker modes ({@code ADHAR_TEMPORAL_MODE}). */
    public enum Mode {
        /** Polls its task queue (the default). */
        WORKER,
        /** Starts and signals workflows only; never polls ({@code spring.temporal.start-workers=false}). */
        CLIENT
    }

    /** Whether the kit configures Temporal at all. Off: the Temporal starter runs exactly as the application configures it. */
    private boolean enabled = true;

    /** ADHAR_TEMPORAL_TASK_QUEUE: the task queue the DurableWorker declares. */
    private String taskQueue;

    /** ADHAR_TEMPORAL_MODE. */
    private Mode mode = Mode.WORKER;

    /**
     * On shutdown, how long running tasks get to finish after polling stops. Keep it at least five seconds
     * below the pod's terminationGracePeriodSeconds (60 s in the templates).
     */
    private Duration shutdownTimeout = Duration.ofSeconds(45);

    /**
     * Use Jackson 3 for the default JSON payload converter (the SDK's experimental
     * {@code JacksonJsonPayloadConverter.setDefaultAsJackson3(true, true)}, with Jackson 2 wire defaults).
     * Off by default: a history recorded with one converter must replay with the same one.
     */
    private boolean jackson3 = false;

    private final Tls tls = new Tls();
    private final Oidc oidc = new Oidc();
    private final SearchAttributes searchAttributes = new SearchAttributes();

    /** TLS to the platform's frontend. */
    public static class Tls {
        /** ADHAR_TEMPORAL_TLS. */
        private boolean enabled;
        /** ADHAR_TEMPORAL_TLS_SERVER_NAME: the name the frontend's certificate carries. */
        private String serverName;
        /** ADHAR_TEMPORAL_CA_FILE: the platform's Temporal CA (ConfigMap adhar-temporal-ca), PEM. */
        private String caFile;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getServerName() {
            return serverName;
        }

        public void setServerName(String serverName) {
            this.serverName = serverName;
        }

        public String getCaFile() {
            return caFile;
        }

        public void setCaFile(String caFile) {
            this.caFile = caFile;
        }
    }

    /**
     * The service's own Keycloak client (client_credentials), authenticated by its Kubernetes ServiceAccount
     * token ({@code client-assertion-file}, design 0029 T6-15), by its client secret, or by the assertion with
     * the secret as the fallback while the platform registers the ServiceAccount client.
     */
    public static class Oidc {
        /** ADHAR_TEMPORAL_OIDC_ISSUER: the realm; the token endpoint is derived from it when token-url is unset. */
        private String issuer;
        /** ADHAR_TEMPORAL_OIDC_TOKEN_URL: the realm's token endpoint. */
        private String tokenUrl;
        /** ADHAR_TEMPORAL_OIDC_CLIENT_ID: {@code temporal-w-<namespace>-<worker>}. */
        private String clientId;
        /** ADHAR_TEMPORAL_OIDC_CLIENT_SECRET_FILE: the mounted Secret {@code temporal-w-<worker>}, re-read on every refresh. */
        private String clientSecretFile;
        /**
         * ADHAR_TEMPORAL_OIDC_CLIENT_ASSERTION_FILE: the projected ServiceAccount token (audience = the realm),
         * sent as a jwt-bearer {@code client_assertion} and re-read on every refresh. Keycloak finds the client
         * by the token's issuer and subject ({@code temporal-w-<namespace>.<worker>}), so no client id is sent.
         */
        private String clientAssertionFile;
        /** How long before the token's {@code exp} a new one is fetched (tokens live 300 s, design 0029 D-21). */
        private Duration refreshBeforeExpiry = Duration.ofSeconds(60);

        public String getIssuer() {
            return issuer;
        }

        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }

        public String getTokenUrl() {
            return tokenUrl;
        }

        public void setTokenUrl(String tokenUrl) {
            this.tokenUrl = tokenUrl;
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getClientSecretFile() {
            return clientSecretFile;
        }

        public void setClientSecretFile(String clientSecretFile) {
            this.clientSecretFile = clientSecretFile;
        }

        public String getClientAssertionFile() {
            return clientAssertionFile;
        }

        public void setClientAssertionFile(String clientAssertionFile) {
            this.clientAssertionFile = clientAssertionFile;
        }

        public Duration getRefreshBeforeExpiry() {
            return refreshBeforeExpiry;
        }

        public void setRefreshBeforeExpiry(Duration refreshBeforeExpiry) {
            this.refreshBeforeExpiry = refreshBeforeExpiry;
        }

        /** @return the token endpoint: {@code token-url}, else {@code <issuer>/protocol/openid-connect/token}, else null */
        public String effectiveTokenUrl() {
            if (has(tokenUrl)) {
                return tokenUrl;
            }
            if (has(issuer)) {
                return issuer.replaceAll("/+$", "") + "/protocol/openid-connect/token";
            }
            return null;
        }

        boolean anySet() {
            return has(issuer) || has(tokenUrl) || has(clientId) || has(clientSecretFile) || has(clientAssertionFile);
        }

        /**
         * A token endpoint and at least one whole credential: the assertion file, or the client id with its
         * secret file. Half a secret credential is refused even beside an assertion, because it is the
         * fallback and would fail exactly when it is needed.
         */
        boolean allSet() {
            boolean secret = has(clientId) && has(clientSecretFile);
            boolean halfSecret = has(clientId) != has(clientSecretFile);
            return has(effectiveTokenUrl()) && !halfSecret && (secret || has(clientAssertionFile));
        }
    }

    /** The search attributes the kit stamps on every workflow this service starts (design 0029 §4.7). */
    public static class SearchAttributes {
        /**
         * Stamp {@code AdharApplication} / {@code AdharEnvironment}. Unset: on when the service authenticates
         * to the platform (its TemporalNamespace registers both), off against a development server, which
         * would refuse a start naming an unregistered attribute.
         */
        private Boolean enabled;
        /** AdharApplication; unset: {@code spring.application.name}. */
        private String application;
        /** AdharEnvironment; unset: {@code ADHAR_ENVIRONMENT}, else {@code POD_NAMESPACE}, else {@code local}. */
        private String environment;

        public Boolean getEnabled() {
            return enabled;
        }

        public void setEnabled(Boolean enabled) {
            this.enabled = enabled;
        }

        public String getApplication() {
            return application;
        }

        public void setApplication(String application) {
            this.application = application;
        }

        public String getEnvironment() {
            return environment;
        }

        public void setEnvironment(String environment) {
            this.environment = environment;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTaskQueue() {
        return taskQueue;
    }

    public void setTaskQueue(String taskQueue) {
        this.taskQueue = taskQueue;
    }

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode;
    }

    public Duration getShutdownTimeout() {
        return shutdownTimeout;
    }

    public void setShutdownTimeout(Duration shutdownTimeout) {
        this.shutdownTimeout = shutdownTimeout;
    }

    public boolean isJackson3() {
        return jackson3;
    }

    public void setJackson3(boolean jackson3) {
        this.jackson3 = jackson3;
    }

    public Tls getTls() {
        return tls;
    }

    public Oidc getOidc() {
        return oidc;
    }

    public SearchAttributes getSearchAttributes() {
        return searchAttributes;
    }

    /** @return true when the service authenticates with a Keycloak token (on the platform) */
    public boolean authenticated() {
        return oidc.anySet();
    }

    /** @return whether the search attributes are stamped (see {@link SearchAttributes#getEnabled()}) */
    public boolean stampsSearchAttributes() {
        return searchAttributes.enabled != null ? searchAttributes.enabled : authenticated();
    }

    /**
     * Refuses a configuration the service must not run with, naming the property: a token sent without TLS,
     * half an OIDC client, TLS without a CA, a worker without a task queue, or the interpreter's namespace
     * (only the platform's interpreter may write {@code <namespace>.adhar}; design 0029 D-36).
     *
     * @param namespace the Temporal namespace ({@code spring.temporal.namespace})
     * @return every problem found; empty when the configuration is usable
     */
    public List<String> problems(String namespace) {
        List<String> problems = new ArrayList<>();
        if (mode == Mode.WORKER && !has(taskQueue)) {
            problems.add("adhar.temporal.task-queue (ADHAR_TEMPORAL_TASK_QUEUE) is empty");
        }
        if (namespace != null && namespace.endsWith(".adhar")) {
            problems.add("spring.temporal.namespace " + namespace + " belongs to the platform's interpreter;"
                    + " a service uses the namespace without .adhar");
        }
        if (oidc.anySet() && !oidc.allSet()) {
            problems.add("adhar.temporal.oidc.token-url (or issuer), client-id and client-secret-file"
                    + " (ADHAR_TEMPORAL_OIDC_*) go together, client-assertion-file may stand in for the last two;"
                    + " set a whole credential or none");
        }
        if (oidc.anySet() && !tls.enabled) {
            problems.add("a token must never cross the network in clear text: set adhar.temporal.tls.enabled"
                    + " (ADHAR_TEMPORAL_TLS=true) with adhar.temporal.tls.ca-file");
        }
        if (tls.enabled && !has(tls.caFile)) {
            problems.add("adhar.temporal.tls.enabled is on but adhar.temporal.tls.ca-file (ADHAR_TEMPORAL_CA_FILE)"
                    + " is empty: the frontend's certificate cannot be verified");
        }
        if (shutdownTimeout == null || shutdownTimeout.isNegative()) {
            problems.add("adhar.temporal.shutdown-timeout must be zero or more");
        }
        return problems;
    }

    /**
     * Fails the start, naming every problem, when {@link #problems(String)} finds any.
     *
     * @param namespace the Temporal namespace
     * @throws IllegalStateException naming the properties at fault
     */
    public void validate(String namespace) {
        List<String> problems = problems(namespace);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Temporal connection refused: " + String.join("; ", problems));
        }
    }

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }
}
