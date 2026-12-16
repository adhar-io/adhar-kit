package com.adhar.kit.temporal.durable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The few Kubernetes API calls {@link AdharDurableWorkflows} makes, as the pod's own ServiceAccount, with
 * the JDK's {@link HttpClient} (no Kubernetes client library in a service; the same approach as
 * adhar-kit-batch's {@code KubernetesOwnerLookup}). The token is re-read for every call: projected
 * ServiceAccount tokens rotate.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class KubernetesApi {

    /** Where Kubernetes mounts the pod's ServiceAccount credentials. */
    public static final Path SERVICE_ACCOUNT = Path.of("/var/run/secrets/kubernetes.io/serviceaccount");

    static final ObjectMapper JSON = new ObjectMapper();

    private final URI apiServer;
    private final Supplier<String> token;
    private final HttpClient client;
    private final Duration timeout;

    /** An answer: the status code and the parsed body ({@code {}} when there is none). */
    public record Response(int status, JsonNode body) {
        /** @return the API server's message, for an error */
        public String message() {
            return body.path("message").asText("HTTP " + status);
        }
    }

    /**
     * @param apiServer the API server's base URI
     * @param token     supplies the bearer token
     * @param client    the HTTP client, trusting the cluster's CA
     * @param timeout   per request
     */
    public KubernetesApi(URI apiServer, Supplier<String> token, HttpClient client, Duration timeout) {
        this.apiServer = apiServer;
        this.token = token;
        this.client = client;
        this.timeout = timeout;
    }

    /**
     * The in-cluster API: {@code KUBERNETES_SERVICE_HOST}/{@code _PORT}, the ServiceAccount token and CA.
     *
     * @param timeout per request
     * @return the API, or null outside a cluster (no service host or no token)
     */
    public static KubernetesApi inCluster(Duration timeout) {
        return inCluster(System::getenv, SERVICE_ACCOUNT, timeout);
    }

    /**
     * {@link #inCluster(Duration)} with the environment and the ServiceAccount directory given, so a test
     * decides whether it is "in a cluster" rather than the machine it runs on: the kit's release pipeline
     * runs the tests inside a pod, where the real ones are always present.
     *
     * @param env            reads an environment variable
     * @param serviceAccount the directory holding {@code token} and {@code ca.crt}
     * @param timeout        per request
     * @return the API, or null outside a cluster (no service host or no token)
     */
    static KubernetesApi inCluster(Function<String, String> env, Path serviceAccount, Duration timeout) {
        String host = env.apply("KUBERNETES_SERVICE_HOST");
        String port = Optional.ofNullable(env.apply("KUBERNETES_SERVICE_PORT")).filter(p -> !p.isBlank()).orElse("443");
        Path tokenFile = serviceAccount.resolve("token");
        if (host == null || host.isBlank() || !Files.isReadable(tokenFile)) {
            return null;
        }
        String authority = host.contains(":") ? "[" + host + "]" : host;
        HttpClient client;
        try {
            client = HttpClient.newBuilder().connectTimeout(timeout)
                    .sslContext(sslContext(serviceAccount.resolve("ca.crt"))).build();
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("cannot trust the cluster CA: " + e.getMessage(), e);
        }
        return new KubernetesApi(URI.create("https://" + authority + ":" + port), () -> read(tokenFile), client, timeout);
    }

    /** @return the API server's base URI */
    URI apiServer() {
        return apiServer;
    }

    /**
     * @return the pod's namespace (the ServiceAccount's namespace file, else {@code POD_NAMESPACE}), or null
     */
    public static String podNamespace() {
        Path file = SERVICE_ACCOUNT.resolve("namespace");
        if (Files.isReadable(file)) {
            return read(file);
        }
        String env = System.getenv("POD_NAMESPACE");
        return env == null || env.isBlank() ? null : env.strip();
    }

    /**
     * @param path an API path
     * @return the answer
     */
    public Response get(String path) {
        return send(request(path).GET().build());
    }

    /**
     * @param path an API path
     * @param body the object
     * @return the answer
     */
    public Response post(String path, JsonNode body) {
        return send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(apiServer.resolve(path)).timeout(timeout)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token.get());
    }

    private Response send(HttpRequest request) {
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new DurableWorkflowsException("the Kubernetes API cannot be reached: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DurableWorkflowsException("interrupted while calling the Kubernetes API", e);
        }
        JsonNode body;
        try {
            String text = response.body();
            body = JSON.readTree(text == null || text.isBlank() ? "{}" : text);
        } catch (IOException e) {
            body = JSON.createObjectNode();
        }
        return new Response(response.statusCode(), body);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file).strip();
        } catch (IOException e) {
            throw new DurableWorkflowsException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    static SSLContext sslContext(Path caFile) throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        try (InputStream in = Files.newInputStream(caFile)) {
            int i = 0;
            for (Certificate c : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                store.setCertificateEntry("cluster-ca-" + i++, c);
            }
        }
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }
}
