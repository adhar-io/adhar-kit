package com.adhar.kit.batch.lineage;

import com.adhar.kit.batch.support.BatchTestApplication;
import com.adhar.kit.batch.support.LineageJobs;
import com.adhar.kit.batch.support.PostgresDatabases;
import com.adhar.kit.batch.support.TestJobs;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lineage (KIT-4.2, design 0025 §5.11, D11) end to end: a Spring Boot context with the kit's
 * auto-configuration, a job reading and writing PostgreSQL 18 through the kit's own reader and
 * writer, and a WireMock OpenLineage receiver at the endpoint the {@code BatchJob} composition sets.
 */
@Testcontainers(disabledWithoutDocker = true)
class LineageTestContainerTest {

    private static final String ENDPOINT = "/api/v1/openlineage/lineage";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final WireMockServer receiver = new WireMockServer(options().dynamicPort());
    private String url;

    @BeforeEach
    void setUp() {
        receiver.start();
        url = PostgresDatabases.createDatabase("lineage");
    }

    @AfterEach
    void tearDown() {
        receiver.stop();
    }

    private ConfigurableApplicationContext context(Map<String, Object> extra) {
        Map<String, Object> properties = BatchTestApplication.postgres(url);
        properties.put("OPENLINEAGE_URL", receiver.baseUrl());
        properties.put("OPENLINEAGE_ENDPOINT", ENDPOINT);
        properties.put("OPENLINEAGE_NAMESPACE", "adhar/acme/core/dev");
        properties.put("OPENLINEAGE_API_KEY", "bot-token");
        properties.put("ADHAR_BATCH_NAME", "nightly-orders");
        properties.put("adhar.batch.lineage.flush-timeout", "1s");
        properties.putAll(extra);
        return BatchTestApplication.builder(LineageJobs.class).properties(properties).run();
    }

    private static JobExecution run(ConfigurableApplicationContext context, String job) throws Exception {
        return context.getBean(JobOperator.class).start(context.getBean(job, Job.class),
                new JobParametersBuilder().addLong("run", System.nanoTime()).toJobParameters());
    }

    private List<JsonNode> events() throws Exception {
        List<JsonNode> events = new java.util.ArrayList<>();
        for (LoggedRequest request : receiver.findAll(postRequestedFor(urlEqualTo(ENDPOINT)))) {
            events.add(JSON.readTree(request.getBodyAsString()));
        }
        return events;
    }

    private static double counted(ConfigurableApplicationContext context, String result) {
        var counter = context.getBean(MeterRegistry.class).find(OpenLineageEmitter.METER).tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    @DisplayName("START and COMPLETE reach the receiver with the API key, the job <ADHAR_BATCH_NAME>.<job> in "
            + "OPENLINEAGE_NAMESPACE, and the kit reader's and writer's tables as inputs and outputs")
    void startAndComplete() throws Exception {
        receiver.stubFor(post(urlEqualTo(ENDPOINT)).willReturn(aResponse().withStatus(201)));
        double sent;
        try (ConfigurableApplicationContext context = context(Map.of())) {
            TestJobs.seed(context.getBean(JdbcTemplate.class), 25);
            assertThat(run(context, LineageJobs.JOB).getStatus()).isEqualTo(BatchStatus.COMPLETED);
            context.getBean(OpenLineageEmitter.class).flush();
            sent = counted(context, "sent");
        }

        receiver.verify(2, postRequestedFor(urlEqualTo(ENDPOINT))
                .withHeader("Authorization", equalTo("Bearer bot-token")));
        List<JsonNode> events = events();
        assertThat(events).extracting(event -> event.get("eventType").asText()).containsExactly("START", "COMPLETE");
        assertThat(sent).isEqualTo(2);
        URI database = URI.create(url.substring("jdbc:".length()));
        String namespace = "postgresql://" + database.getHost() + ":" + database.getPort();
        String db = database.getPath().substring(1);
        for (JsonNode event : events) {
            assertThat(event.at("/job/namespace").asText()).isEqualTo("adhar/acme/core/dev");
            assertThat(event.at("/job/name").asText()).isEqualTo("nightly-orders.lineageJob");
            assertThat(event.at("/inputs/0/namespace").asText()).isEqualTo(namespace);
            assertThat(event.at("/inputs/0/name").asText()).isEqualTo(db + ".public.source_items");
            assertThat(event.at("/outputs/0/namespace").asText()).isEqualTo(namespace);
            assertThat(event.at("/outputs/0/name").asText()).isEqualTo(db + ".public.chunked_items");
            assertThat(event.get("inputs")).hasSize(1);
            assertThat(event.get("outputs")).hasSize(1);
        }
        assertThat(events.get(1).at("/run/runId").asText()).isEqualTo(events.get(0).at("/run/runId").asText());
    }

    @Test
    @DisplayName("a failed run sends FAIL with its error")
    void fail() throws Exception {
        receiver.stubFor(post(urlEqualTo(ENDPOINT)).willReturn(aResponse().withStatus(200)));
        try (ConfigurableApplicationContext context = context(Map.of())) {
            assertThat(run(context, LineageJobs.BROKEN_JOB).getStatus()).isEqualTo(BatchStatus.FAILED);
        }

        List<JsonNode> events = events();
        assertThat(events).extracting(event -> event.get("eventType").asText()).containsExactly("START", "FAIL");
        assertThat(events.get(1).at("/run/facets/errorMessage/message").asText()).contains("the source table is gone");
        assertThat(events.get(1).at("/job/name").asText()).isEqualTo("nightly-orders.brokenLineageJob");
    }

    @Test
    @DisplayName("a receiver answering 401: the run completes as if lineage were off, and both events are counted "
            + "failed")
    void refused() throws Exception {
        receiver.stubFor(post(urlEqualTo(ENDPOINT)).willReturn(aResponse().withStatus(401)));
        try (ConfigurableApplicationContext context = context(Map.of())) {
            TestJobs.seed(context.getBean(JdbcTemplate.class), 5);
            assertThat(run(context, LineageJobs.JOB).getStatus()).isEqualTo(BatchStatus.COMPLETED);
            context.getBean(OpenLineageEmitter.class).flush();
            assertThat(counted(context, "failed")).isEqualTo(2);
            assertThat(counted(context, "sent")).isZero();
        }
    }

    @Test
    @DisplayName("a receiver that never answers: the run does not wait for it, and closing the application waits "
            + "the flush timeout and no longer")
    void hung() throws Exception {
        receiver.stubFor(post(urlEqualTo(ENDPOINT)).willReturn(aResponse().withStatus(200).withFixedDelay(30_000)));
        ConfigurableApplicationContext context = context(Map.of("adhar.batch.lineage.request-timeout", "60s"));
        OpenLineageEmitter emitter = context.getBean(OpenLineageEmitter.class);
        long closing;
        try {
            TestJobs.seed(context.getBean(JdbcTemplate.class), 5);
            long started = System.nanoTime();
            assertThat(run(context, LineageJobs.JOB).getStatus()).isEqualTo(BatchStatus.COMPLETED);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).as("the run never waits for the receiver")
                    .isLessThan(Duration.ofSeconds(10));
        } finally {
            closing = System.nanoTime();
            context.close();
        }
        Duration closed = Duration.ofNanos(System.nanoTime() - closing);
        assertThat(closed).as("flush timeout 1s, plus the rest of the shutdown").isLessThan(Duration.ofSeconds(4));
        assertThat(emitter.events(OpenLineageEmitter.UNSENT)).isEqualTo(2);
    }
}
