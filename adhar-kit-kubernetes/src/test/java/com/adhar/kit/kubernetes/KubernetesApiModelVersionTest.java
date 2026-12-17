package com.adhar.kit.kubernetes;

import com.sun.net.httpserver.HttpServer;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1Pod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The Kubernetes Java client on the kit's classpath can read a pod exactly as a
 * Kubernetes 1.38 apiserver returns it.
 *
 * <p>1.38 defaults a new probe field, {@code httpGet.protocol: HTTP1}, on every
 * pod, and the client-java models refuse any field they were not generated
 * with. spring-cloud-kubernetes reads the service's OWN pod at startup
 * ({@code KubernetesClientPodUtils}, called from the discovery health-indicator
 * initializer) with {@code CoreV1Api.readNamespacedPod(name, ns).execute()}, so
 * on client-java 27.x every kit service crash-looped on a 1.38 cluster with
 * <pre>
 * IllegalArgumentException: The field `protocol` in the JSON string is not
 * defined in the `V1HTTPGetAction` properties
 * </pre>
 * (DigitalOcean, 2026-12-17: transaction-service, ProgressDeadlineExceeded).
 * The fixture is that pod, as the apiserver served it, with the service renamed.
 * adhar-kit-parent pins io.kubernetes:client-java* to the 1.38 models; drop the
 * pin below 28.0.0 and this test fails with the same exception.
 */
class KubernetesApiModelVersionTest {

    private static final String NAMESPACE = "dev";
    private static final String POD = "sample-service-76949fff94-c9bbc";

    private HttpServer server;

    @BeforeEach
    void serveThePodAsAKubernetes138ApiserverDoes() throws IOException {
        byte[] pod;
        try (InputStream in = getClass().getResourceAsStream("/kubernetes-1.38/pod.json")) {
            assertNotNull(in, "fixture kubernetes-1.38/pod.json");
            pod = in.readAllBytes();
        }
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/v1/namespaces/" + NAMESPACE + "/pods/" + POD, exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, pod.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(pod);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void aServiceCanReadItsOwnPodFromAKubernetes138Apiserver() throws Exception {
        ApiClient client = new ApiClient();
        client.setBasePath("http://127.0.0.1:" + server.getAddress().getPort());

        // The call KubernetesClientPodUtils makes for the current pod.
        V1Pod pod = new CoreV1Api(client).readNamespacedPod(POD, NAMESPACE).execute();

        assertEquals(POD, pod.getMetadata().getName());
        assertEquals("/actuator/health/liveness",
                pod.getSpec().getContainers().get(0).getLivenessProbe().getHttpGet().getPath());
    }
}
