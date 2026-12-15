package com.adhar.kit.temporal.durable;

import com.adhar.kit.temporal.support.MutableClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T5-K1: a service starts a canvas definition by creating a DurableRun as itself, in its own namespace,
 * with the spec hash the interpreter will compute and the actor the API server says it is (P5).
 */
class AdharDurableWorkflowsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NS = "shop-dev";
    private static final String DEFINITION = "/apis/workflows.adhar.io/v1alpha1/namespaces/shop-dev/durableworkflows/release-check";
    private static final String RUNS = "/apis/workflows.adhar.io/v1alpha1/namespaces/shop-dev/durableruns";
    /** The first shared vector: its hash is what the interpreter computes for this spec. */
    private static final String SPEC = "{\"contract\":1,\"entrypoint\":\"main\",\"templates\":[{\"name\":\"main\",\"suspend\":{\"duration\":\"1s\"}}]}";
    private static final String SPEC_HASH = "sha256:e4088f17462c60257e8648069d907a1f0c7d5ec0da781c438113816fd248139d";
    private static final String SA = "system:serviceaccount:shop-dev:orders";

    private WireMockServer api;
    private AdharDurableWorkflows durable;
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T00:00:00Z"));

    @BeforeEach
    void start() {
        api = new WireMockServer(options().dynamicPort());
        api.start();
        KubernetesApi k8s = new KubernetesApi(URI.create(api.baseUrl()), () -> "sa-token", HttpClient.newHttpClient(), Duration.ofSeconds(5));
        durable = new AdharDurableWorkflows(k8s, NS, clock, Duration.ofMillis(1));
        api.stubFor(get(DEFINITION).willReturn(json(200, "{\"metadata\":{\"name\":\"release-check\",\"annotations\":"
                + "{\"adhar.io/spec-hash\":\"sha256:stale\"}},\"spec\":" + SPEC + "}")));
        api.stubFor(post(AdharDurableWorkflows.SELF_SUBJECT_REVIEW).willReturn(json(201, "{\"status\":{\"userInfo\":{\"username\":\""
                + SA + "\",\"groups\":[\"system:serviceaccounts\",\"system:serviceaccounts:shop-dev\",\"system:authenticated\"]}}}")));
        api.stubFor(post(RUNS).willReturn(json(201, "{\"metadata\":{\"name\":\"release-check-x7k2p\",\"namespace\":\"shop-dev\","
                + "\"uid\":\"u-1\"},\"spec\":{\"definition\":{\"name\":\"release-check\",\"specHash\":\"" + SPEC_HASH + "\"}}}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
    }

    private JsonNode createdRun() throws Exception {
        List<LoggedRequest> requests = api.findAll(postRequestedFor(urlEqualTo(RUNS)));
        assertThat(requests).hasSize(1);
        return JSON.readTree(requests.getFirst().getBodyAsString());
    }

    @Test
    void aRunIsRequestedAsTheServiceWithTheInterpretersSpecHash() throws Exception {
        DurableRunRef run = durable.start("release-check", Map.of("version", "1.4.2"));

        assertThat(run).isEqualTo(new DurableRunRef(NS, "release-check-x7k2p", "u-1", "release-check", SPEC_HASH));
        JsonNode body = createdRun();
        assertThat(body.path("apiVersion").asText()).isEqualTo("workflows.adhar.io/v1alpha1");
        assertThat(body.path("kind").asText()).isEqualTo("DurableRun");
        assertThat(body.path("metadata").path("generateName").asText()).isEqualTo("release-check-");
        JsonNode spec = body.path("spec");
        // P5: exactly the caller, as the API server authenticated it.
        assertThat(spec.path("actor").path("username").asText()).isEqualTo(SA);
        assertThat(spec.path("actor").path("groups")).extracting(JsonNode::asText)
                .containsExactly("system:serviceaccounts", "system:serviceaccounts:shop-dev", "system:authenticated");
        // The hash of the spec as it is now, not the (stale) annotation.
        assertThat(spec.path("definition").path("specHash").asText()).isEqualTo(SPEC_HASH);
        assertThat(spec.path("definition").path("name").asText()).isEqualTo("release-check");
        assertThat(spec.path("parameters").path("version").asText()).isEqualTo("1.4.2");
        assertThat(spec.has("workflow")).as("a canvas run names a definition, never a workflow type").isFalse();
        assertThat(spec.has("input")).as("a canvas run takes parameters, not input").isFalse();
        api.verify(postRequestedFor(urlEqualTo(RUNS)).withHeader("Authorization", equalTo("Bearer sa-token")));
    }

    @Test
    void noParametersMeansNoParametersField() throws Exception {
        durable.start("release-check", null);

        assertThat(createdRun().path("spec").has("parameters")).isFalse();
    }

    @Test
    void aChosenNameMakesARetrySafe() throws Exception {
        api.stubFor(post(RUNS).willReturn(json(409, "{\"message\":\"already exists\"}")));
        api.stubFor(get(RUNS + "/nightly-2026-12-10").willReturn(json(200, "{\"metadata\":{\"name\":\"nightly-2026-12-10\","
                + "\"uid\":\"u-9\"},\"spec\":{\"definition\":{\"name\":\"release-check\",\"specHash\":\"" + SPEC_HASH + "\"}}}")));

        DurableRunRef run = durable.start("release-check", Map.of(), "nightly-2026-12-10");

        assertThat(run.uid()).isEqualTo("u-9");
        assertThat(createdRun().path("metadata").path("name").asText()).isEqualTo("nightly-2026-12-10");
    }

    @Test
    void aChosenNameTakenByAnotherDefinitionIsRefused() {
        api.stubFor(post(RUNS).willReturn(json(409, "{}")));
        api.stubFor(get(RUNS + "/taken").willReturn(json(200, "{\"spec\":{\"definition\":{\"name\":\"other\"}}}")));

        assertThatThrownBy(() -> durable.start("release-check", Map.of(), "taken"))
                .isInstanceOf(DurableWorkflowsException.class).hasMessageContaining("'other'");
    }

    @Test
    void aMissingDefinitionIsNamed() {
        api.stubFor(get(DEFINITION).willReturn(json(404, "{}")));

        assertThatThrownBy(() -> durable.start("release-check", Map.of()))
                .isInstanceOf(DurableWorkflowsException.class).hasMessage("DurableWorkflow shop-dev/release-check does not exist");
    }

    @Test
    void aMissingGrantIsNamed() {
        api.stubFor(post(RUNS).willReturn(json(403, "{\"message\":\"durableruns is forbidden\"}")));

        assertThatThrownBy(() -> durable.start("release-check", Map.of()))
                .isInstanceOf(DurableWorkflowsException.class)
                .hasMessageContaining("may not create durableruns in shop-dev")
                .hasMessageContaining("durableruns is forbidden");
    }

    @Test
    void anAdmissionRefusalCarriesTheServersMessage() {
        api.stubFor(post(RUNS).willReturn(json(422, "{\"message\":\"spec.actor.username must be the caller\"}")));

        assertThatThrownBy(() -> durable.start("release-check", Map.of()))
                .isInstanceOf(DurableWorkflowsException.class).hasMessageContaining("must be the caller");
    }

    @Test
    void anUnknownCallerIsRefused() {
        api.stubFor(post(AdharDurableWorkflows.SELF_SUBJECT_REVIEW).willReturn(json(201, "{\"status\":{}}")));

        assertThatThrownBy(() -> durable.start("release-check", Map.of()))
                .isInstanceOf(DurableWorkflowsException.class).hasMessageContaining("named no user");
    }

    @Test
    void aServerErrorIsReported() {
        api.stubFor(get(DEFINITION).willReturn(json(500, "{\"message\":\"etcd timeout\"}")));

        assertThatThrownBy(() -> durable.start("release-check", Map.of()))
                .isInstanceOf(DurableWorkflowsException.class).hasMessageContaining("etcd timeout");
    }

    @Test
    void parametersAreHeldToTheCrdsLimitsBeforeAnythingIsSent() {
        Map<String, String> many = new HashMap<>();
        for (int i = 0; i <= AdharDurableWorkflows.MAX_PARAMETERS; i++) {
            many.put("p" + i, "v");
        }
        assertThatThrownBy(() -> durable.start("release-check", many)).hasMessageContaining("at most 64");
        assertThatThrownBy(() -> durable.start("release-check", Map.of("big", "x".repeat(8193)))).hasMessageContaining("8193");
        assertThatThrownBy(() -> durable.start("release-check", Map.of(" ", "v"))).hasMessageContaining("no name");
        assertThatThrownBy(() -> durable.start("Not_A_Name", Map.of())).hasMessageContaining("not a Kubernetes object name");
        assertThatThrownBy(() -> durable.start("release-check", Map.of(), "UPPER")).hasMessageContaining("requestName");
        assertThat(api.getAllServeEvents()).isEmpty();
    }

    @Test
    void aLongDefinitionNameStillMakesAValidGenerateName() {
        assertThat(AdharDurableWorkflows.prefix("a".repeat(100))).hasSize(58).endsWith("a-");
        assertThat(AdharDurableWorkflows.prefix("x".repeat(56) + ".-yy")).isEqualTo("x".repeat(56) + "-");
    }

    @Test
    void theOutcomeIsReadFromTheRequestsStatus() {
        DurableRunRef run = new DurableRunRef(NS, "r1", "u", "release-check", SPEC_HASH);
        api.stubFor(get(RUNS + "/r1").willReturn(json(200, "{\"status\":{\"phase\":\"Accepted\",\"workflowId\":\"release-check-1a2b3c4d\","
                + "\"runId\":\"run-1\",\"temporalNamespace\":\"shop-dev.adhar\"}}")));

        DurableRunStatus status = durable.awaitDecision(run, Duration.ofSeconds(5));

        assertThat(status).isEqualTo(new DurableRunStatus("Accepted", "", "", "release-check-1a2b3c4d", "run-1", "shop-dev.adhar"));
        assertThat(status.decided()).isTrue();
        assertThat(status.refused()).isFalse();
    }

    @Test
    void awaitingStopsAtTheTimeoutWithTheLastStatus() {
        DurableRunRef run = new DurableRunRef(NS, "r2", "u", "release-check", SPEC_HASH);
        api.stubFor(get(RUNS + "/r2").willReturn(json(200, "{\"status\":{\"phase\":\"Pending\"}}")));
        AdharDurableWorkflows ticking = new AdharDurableWorkflows(
                new KubernetesApi(URI.create(api.baseUrl()), () -> "t", HttpClient.newHttpClient(), Duration.ofSeconds(5)), NS,
                new java.time.Clock() {
                    private Instant now = Instant.EPOCH;

                    @Override
                    public java.time.ZoneId getZone() {
                        return java.time.ZoneOffset.UTC;
                    }

                    @Override
                    public java.time.Clock withZone(java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        now = now.plusSeconds(1);
                        return now;
                    }
                }, Duration.ofMillis(1));

        DurableRunStatus status = ticking.awaitDecision(run, Duration.ofSeconds(3));

        assertThat(status.phase()).isEqualTo("Pending");
        assertThat(status.decided()).isFalse();
    }

    @Test
    void aSettledAndDeletedRequestIsExplained() {
        api.stubFor(get(RUNS + "/gone").willReturn(json(404, "{}")));

        assertThatThrownBy(() -> durable.status(new DurableRunRef(NS, "gone", "u", "d", "h")))
                .hasMessageContaining("settled more than a week ago");
    }

    @Test
    void outsideAPodNothingIsAttempted() {
        AdharDurableWorkflows nowhere = new AdharDurableWorkflows(null, null, clock, Duration.ofSeconds(1));

        assertThatThrownBy(() -> nowhere.start("release-check", Map.of())).hasMessageContaining("namespace is unknown");
        AdharDurableWorkflows noApi = new AdharDurableWorkflows(null, NS, clock, Duration.ofSeconds(1));
        assertThatThrownBy(() -> noApi.start("release-check", Map.of())).hasMessageContaining("no Kubernetes API").hasMessageContaining("automountServiceAccountToken: false");
    }
}
