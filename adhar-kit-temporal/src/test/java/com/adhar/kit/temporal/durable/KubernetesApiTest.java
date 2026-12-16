package com.adhar.kit.temporal.durable;

import com.adhar.kit.temporal.support.TestPki;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KubernetesApiTest {

    @TempDir
    Path dir;

    // "Outside a cluster" is decided by the environment and the ServiceAccount directory the test GIVES,
    // never by the machine: the kit's release pipeline runs these tests inside a pod, where the real
    // KUBERNETES_SERVICE_HOST and /var/run/secrets/kubernetes.io/serviceaccount are always present.

    @Test
    void outsideAClusterThereIsNoApi() {
        assertThat(KubernetesApi.inCluster(Map.<String, String>of()::get, dir.resolve("none"), Duration.ofSeconds(1))).isNull();
    }

    @Test
    void aServiceHostWithoutATokenIsNotACluster() {
        assertThat(KubernetesApi.inCluster(Map.of("KUBERNETES_SERVICE_HOST", "10.96.0.1")::get, dir.resolve("none"),
                Duration.ofSeconds(1))).isNull();
    }

    @Test
    void insideAClusterTheApiIsTheServiceHostWithTheServiceAccount() throws Exception {
        TestPki pki = TestPki.create(dir.resolve("pki"));
        Path serviceAccount = Files.createDirectories(dir.resolve("sa"));
        Files.writeString(serviceAccount.resolve("token"), "t");
        Files.copy(pki.caFile(), serviceAccount.resolve("ca.crt"));

        KubernetesApi api = KubernetesApi.inCluster(
                Map.of("KUBERNETES_SERVICE_HOST", "10.96.0.1", "KUBERNETES_SERVICE_PORT", "6443")::get, serviceAccount,
                Duration.ofSeconds(1));
        assertThat(api).isNotNull();
        assertThat(api.apiServer()).isEqualTo(URI.create("https://10.96.0.1:6443"));

        KubernetesApi ipv6 = KubernetesApi.inCluster(Map.of("KUBERNETES_SERVICE_HOST", "fd00::1")::get, serviceAccount,
                Duration.ofSeconds(1));
        assertThat(ipv6.apiServer()).isEqualTo(URI.create("https://[fd00::1]:443"));
    }

    @Test
    void theClusterCaIsTrusted() throws Exception {
        TestPki pki = TestPki.create(dir.resolve("pki"));

        assertThat(KubernetesApi.sslContext(pki.caFile())).isNotNull();
    }

    @Test
    void anUnreachableApiServerIsReported() {
        KubernetesApi api = new KubernetesApi(URI.create("http://127.0.0.1:1"), () -> "t", HttpClient.newHttpClient(), Duration.ofSeconds(2));

        assertThatThrownBy(() -> api.get("/version")).isInstanceOf(DurableWorkflowsException.class).hasMessageContaining("cannot be reached");
    }
}
