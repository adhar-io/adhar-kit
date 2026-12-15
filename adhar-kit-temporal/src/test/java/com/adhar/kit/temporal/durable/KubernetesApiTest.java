package com.adhar.kit.temporal.durable;

import com.adhar.kit.temporal.support.TestPki;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KubernetesApiTest {

    @TempDir
    Path dir;

    @Test
    void outsideAClusterThereIsNoApi() {
        // The build runs outside a pod: no ServiceAccount token is mounted.
        assertThat(KubernetesApi.inCluster(Duration.ofSeconds(1))).isNull();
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
