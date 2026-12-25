package com.adhar.kit.batch.chunking;

import com.adhar.kit.batch.partition.PartitionWorker;
import com.adhar.kit.batch.runtime.BatchRole;
import com.adhar.kit.batch.runtime.RunContext;
import com.adhar.kit.batch.runtime.RunOutcome;
import com.adhar.kit.batch.runtime.RunTrigger;
import com.adhar.kit.batch.support.BatchTestApplication;
import com.adhar.kit.batch.support.ChunkedJobs;
import com.adhar.kit.batch.support.PostgresDatabases;
import com.adhar.kit.batch.support.RabbitQueues;
import com.adhar.kit.batch.support.TestJobs;
import com.adhar.kit.batch.support.TestThreads;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.integration.chunk.ChunkResponse;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.Serializable;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Remote chunking (KIT-4.1, design 0025 §5.11) across real Spring Boot contexts in one JVM: a
 * manager and workers on one PostgreSQL 18 database, talking through the run's two RabbitMQ 4
 * queues, declared as the platform's {@code Queue} composition declares them. The manager is
 * started through Spring Batch's operator and each worker through the kit's {@link ChunkWorker},
 * so a test decides when each runs, and when one dies.
 */
@Testcontainers(disabledWithoutDocker = true)
class RemoteChunkingTestContainerTest {

    private static final int ROWS = 60;

    private final TestThreads threads = new TestThreads();
    private final List<ConfigurableApplicationContext> contexts = new ArrayList<>();
    private final JobParameters parameters = new JobParametersBuilder().addString("run", "kit-4.1").toJobParameters();
    private final CountDownLatch killed = new CountDownLatch(1);
    private String url;
    private RabbitQueues queues;

    @BeforeEach
    void setUp() {
        ChunkedJobs.Hooks.reset();
        url = PostgresDatabases.createDatabase("remote_chunking");
        queues = RabbitQueues.declare("chunking");
    }

    @AfterEach
    void tearDown() {
        // A worker a test "killed" is parked inside its chunk: let it fall through before the contexts close.
        killed.countDown();
        ChunkedJobs.Hooks.reset();
        contexts.forEach(ConfigurableApplicationContext::close);
        threads.close();
    }

    private ConfigurableApplicationContext context(BatchRole role, String worker, Map<String, Object> extra) {
        Map<String, Object> properties = BatchTestApplication.postgres(url);
        properties.put("adhar.batch.role", role.label());
        properties.put("adhar.batch.distribution", "chunked");
        properties.put("adhar.batch.chunking.poll-interval", "100ms");
        properties.put("adhar.batch.chunking.timeout", "60s");
        properties.put("test.worker", worker);
        properties.putAll(queues.environment());
        properties.putAll(extra);
        ConfigurableApplicationContext context = BatchTestApplication.builder(ChunkedJobs.class).properties(properties)
                .run();
        contexts.add(context);
        return context;
    }

    private ConfigurableApplicationContext manager(Map<String, Object> extra) {
        return context(BatchRole.MANAGER, "manager", extra);
    }

    private ConfigurableApplicationContext worker(String name) {
        return context(BatchRole.WORKER, name, Map.of());
    }

    private CompletableFuture<JobExecution> start(ConfigurableApplicationContext manager) {
        JobOperator operator = manager.getBean(JobOperator.class);
        Job job = manager.getBean(ChunkedJobs.JOB, Job.class);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return operator.start(job, parameters);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }, threads);
    }

    private CompletableFuture<RunOutcome> serve(ConfigurableApplicationContext worker, AtomicBoolean stopping,
                                                String pod) {
        Job job = worker.getBean(ChunkedJobs.JOB, Job.class);
        RunContext context = new RunContext(ChunkedJobs.JOB, "chunker", BatchRole.WORKER, RunTrigger.MANUAL, "",
                "", "", pod, "", "", Optional.empty(), ZoneOffset.UTC, Optional.empty(), "", 1,
                OptionalInt.empty(), "test");
        return CompletableFuture.supplyAsync(() -> worker.getBean(ChunkWorker.class)
                .serve(job, parameters, context, stopping::get), threads);
    }

    private static <T> T within(CompletableFuture<T> future, Duration timeout) throws Exception {
        return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private JdbcTemplate jdbc() {
        return new JdbcTemplate(PostgresDatabases.dataSource(url));
    }

    private int rows() {
        return jdbc().queryForObject("SELECT COUNT(*) FROM CHUNKED_ITEMS", Integer.class);
    }

    private int distinctRows() {
        return jdbc().queryForObject("SELECT COUNT(DISTINCT ID) FROM CHUNKED_ITEMS", Integer.class);
    }

    private static StepExecution step(JobExecution execution) {
        return execution.getStepExecutions().stream().filter(step -> step.getStepName().equals(ChunkedJobs.STEP))
                .findFirst().orElseThrow();
    }

    @Test
    @DisplayName("a manager and two workers: the manager reads, the workers process and write every item once, "
            + "the step counts the workers' writes, and the workers end with the run")
    void managerAndWorkers() throws Exception {
        ConfigurableApplicationContext manager = manager(Map.of());
        TestJobs.seed(manager.getBean(JdbcTemplate.class), ROWS);
        ChunkedJobs.Hooks.ITEM_MILLIS.set(5);
        ConfigurableApplicationContext first = worker("worker-1");
        ConfigurableApplicationContext second = worker("worker-2");

        AtomicBoolean never = new AtomicBoolean();
        CompletableFuture<RunOutcome> one = serve(first, never, "worker-1");
        CompletableFuture<RunOutcome> two = serve(second, never, "worker-2");
        JobExecution execution = within(start(manager), Duration.ofMinutes(2));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        StepExecution step = step(execution);
        assertThat(step.getReadCount()).isEqualTo(ROWS);
        assertThat(step.getWriteCount()).as("the workers' contributions, not the manager's sends").isEqualTo(ROWS);
        assertThat(rows()).isEqualTo(ROWS);
        assertThat(distinctRows()).isEqualTo(ROWS);
        assertThat(jdbc().queryForList("SELECT DISTINCT WORKER FROM CHUNKED_ITEMS", String.class))
                .as("written by the workers, never the manager").doesNotContain("manager").isNotEmpty();
        assertThat(ChunkedJobs.Hooks.reprocessed()).isEmpty();
        assertThat(within(one, Duration.ofSeconds(30)).exitCode()).isZero();
        assertThat(within(two, Duration.ofSeconds(30)).exitCode()).isZero();
        assertThat(first.getBean(ChunkWorker.class).served() + second.getBean(ChunkWorker.class).served())
                .isEqualTo(ROWS / ChunkedJobs.CHUNK);
        assertThat(RabbitQueues.depth(queues.requests())).isZero();
        assertThat(RabbitQueues.depth(queues.requests() + "-dlq")).isZero();
        assertThat(manager.getBean(ChunkingManagerTransport.class).discardedReplies()).isZero();
    }

    @Test
    @DisplayName("a worker killed in the middle of a chunk: the broker gives the unacknowledged chunk to another "
            + "worker, nothing is lost, and the run completes")
    void aWorkerKilledMidChunkLosesNothing() throws Exception {
        ConfigurableApplicationContext manager = manager(Map.of("adhar.batch.chunking.timeout", "20s"));
        TestJobs.seed(manager.getBean(JdbcTemplate.class), ROWS);
        ChunkedJobs.Hooks.ITEM_MILLIS.set(5);
        ConfigurableApplicationContext doomed = worker("doomed");
        ConfigurableApplicationContext survivor = worker("survivor");
        AtomicBoolean once = new AtomicBoolean();
        // The pod dies with the chunk in hand: its connection drops, and nothing of the worker runs again.
        ChunkedJobs.Hooks.DURING.set((worker, id) -> {
            if ("doomed".equals(worker) && once.compareAndSet(false, true)) {
                doomed.getBean(ChunkWorker.class).connectionFactory().resetConnection();
                killed.await();
            }
        });

        AtomicBoolean never = new AtomicBoolean();
        serve(doomed, never, "doomed");
        CompletableFuture<RunOutcome> rest = serve(survivor, never, "survivor");
        JobExecution execution = within(start(manager), Duration.ofMinutes(2));

        assertThat(once).as("the worker was killed").isTrue();
        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(step(execution).getWriteCount()).isEqualTo(ROWS);
        assertThat(rows()).isEqualTo(ROWS);
        assertThat(distinctRows()).isEqualTo(ROWS);
        assertThat(ChunkedJobs.Hooks.reprocessed()).as("the killed worker's chunk was processed again").isNotEmpty();
        assertThat(within(rest, Duration.ofSeconds(30)).exitCode()).isZero();
    }

    @Test
    @DisplayName("a chunk committed to the database whose acknowledgement died with the worker is redelivered, "
            + "written again, and the upsert leaves one row per item")
    void aCommittedButUnacknowledgedChunkIsWrittenOnce() throws Exception {
        ConfigurableApplicationContext manager = manager(Map.of());
        TestJobs.seed(manager.getBean(JdbcTemplate.class), ROWS);
        ConfigurableApplicationContext only = worker("worker-1");
        AtomicBoolean once = new AtomicBoolean();
        ChunkedJobs.Hooks.AFTER_COMMIT.set((worker, id) -> {
            if (once.compareAndSet(false, true)) {
                // After the database commit, before the broker transaction (reply + ack) commits.
                only.getBean(ChunkWorker.class).connectionFactory().resetConnection();
            }
        });

        CompletableFuture<RunOutcome> served = serve(only, new AtomicBoolean(), "worker-1");
        JobExecution execution = within(start(manager), Duration.ofMinutes(2));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(ChunkedJobs.Hooks.reprocessed()).as("one chunk, delivered twice").hasSize(ChunkedJobs.CHUNK);
        assertThat(rows()).as("one row per item").isEqualTo(ROWS);
        assertThat(distinctRows()).isEqualTo(ROWS);
        assertThat(step(execution).getWriteCount()).as("the reply of the lost delivery was never sent")
                .isEqualTo(ROWS);
        assertThat(within(served, Duration.ofSeconds(30)).exitCode()).isZero();
    }

    @Test
    @DisplayName("a reply that answers another execution of the same job instance is discarded, not counted: the "
            + "step's counts are the live execution's own")
    void aStaleReplyIsDiscarded() throws Exception {
        ConfigurableApplicationContext manager = manager(Map.of());
        TestJobs.seed(manager.getBean(JdbcTemplate.class), ROWS);
        ChunkedJobs.Hooks.ITEM_MILLIS.set(20);
        ConfigurableApplicationContext only = worker("worker-1");
        serve(only, new AtomicBoolean(), "worker-1");
        CompletableFuture<JobExecution> run = start(manager);

        JobRepository repository = manager.getBean(JobRepository.class);
        JobExecution live = await().atMost(Duration.ofSeconds(30)).until(() -> {
            JobInstance instance = repository.getJobInstance(ChunkedJobs.JOB, parameters);
            JobExecution last = instance == null ? null : repository.getLastJobExecution(instance);
            return last != null && !last.getStepExecutions().isEmpty() ? last : null;
        }, execution -> execution != null);
        // What a worker of an earlier, failed execution of this instance would still send: same job
        // instance (Spring Batch Integration routes replies by it), an older execution, a sequence the
        // live step also uses, and counts that would inflate the step.
        JobExecution earlier = new JobExecution(live.getId() - 1000, live.getJobInstance(), parameters);
        StepExecution earlierStep = new StepExecution(step(live).getId() - 1000, ChunkedJobs.STEP, earlier);
        StepContribution contribution = new StepContribution(earlierStep);
        contribution.incrementWriteCount(1000);
        ChunkResponse stale = new ChunkResponse(true, 0, live.getJobInstance().getInstanceId(), contribution);
        MessageProperties properties = new MessageProperties();
        properties.setContentType(ChunkCodec.CONTENT_TYPE);
        RabbitQueues.publish(queues.replies(), new Message(new ChunkCodec(List.of()).encode((Serializable) stale),
                properties));

        JobExecution execution = within(run, Duration.ofMinutes(2));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(step(execution).getWriteCount()).as("the stale reply's 1000 writes are not counted").isEqualTo(ROWS);
        assertThat(manager.getBean(ChunkingManagerTransport.class).discardedReplies()).isEqualTo(1);
        assertThat(rows()).isEqualTo(ROWS);
    }

    @Test
    @DisplayName("a poison chunk is retried once, then dead-lettered with its reason, never requeued for ever; "
            + "the manager is told and the step fails")
    void aPoisonChunkGoesToTheDeadLetterQueue() throws Exception {
        ConfigurableApplicationContext manager = manager(Map.of());
        TestJobs.seed(manager.getBean(JdbcTemplate.class), 20);
        ChunkedJobs.Hooks.POISON.set(13);
        ConfigurableApplicationContext only = worker("worker-1");
        serve(only, new AtomicBoolean(), "worker-1");

        JobExecution execution = within(start(manager), Duration.ofMinutes(2));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(step(execution).getExitStatus().getExitDescription()).contains("dead-lettered", "item 13 is poison");
        assertThat(ChunkedJobs.Hooks.PROCESSED.get(13L).get()).as("first delivery and one retry").isEqualTo(2);
        assertThat(only.getBean(ChunkWorker.class).deadLettered()).isEqualTo(1);
        Message dead = await().atMost(Duration.ofSeconds(10)).until(() -> RabbitQueues.take(queues.requests() + "-dlq"),
                message -> message != null);
        assertThat((String) dead.getMessageProperties().getHeader(ChunkWorker.REASON_HEADER))
                .contains("item 13 is poison");
        assertThat(RabbitQueues.depth(queues.requests())).as("not requeued").isZero();
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM CHUNKED_ITEMS WHERE ID BETWEEN 11 AND 15",
                Integer.class)).as("the poison chunk wrote nothing").isZero();
    }

    @Test
    @DisplayName("each role and distribution creates only its own beans")
    void eachRoleCreatesOnlyItsOwnBeans() {
        record Expect(BatchRole role, String distribution, boolean transport, boolean worker, boolean runtime,
                      boolean partitionWorker, boolean remote) { }
        for (Expect expect : List.of(
                new Expect(BatchRole.MANAGER, "chunked", true, false, true, false, true),
                new Expect(BatchRole.WORKER, "chunked", false, true, true, false, true),
                new Expect(BatchRole.SINGLE, "chunked", false, false, true, false, false),
                new Expect(BatchRole.WORKER, "partitioned", false, false, false, true, false),
                // Remote partitioning's worker is defined in every pod of a run that is not chunked (it only
                // runs where the runner hands it a worker's part); a chunked run's pods never get it.
                new Expect(BatchRole.MANAGER, "partitioned", false, false, false, true, false),
                new Expect(BatchRole.SINGLE, null, false, false, false, true, false))) {
            Map<String, Object> properties = BatchTestApplication.h2();
            properties.put("adhar.batch.role", expect.role().label());
            if (expect.distribution() != null) {
                properties.put("adhar.batch.distribution", expect.distribution());
            }
            try (ConfigurableApplicationContext context = BatchTestApplication.builder(ChunkedJobs.class)
                    .properties(properties).run()) {
                String what = expect.toString();
                assertThat(context.getBeanNamesForType(ChunkingManagerTransport.class).length > 0).as(what)
                        .isEqualTo(expect.transport());
                assertThat(context.getBeanNamesForType(StaleReplyGuard.class).length > 0).as(what)
                        .isEqualTo(expect.transport());
                assertThat(context.getBeanNamesForType(ChunkWorker.class).length > 0).as(what)
                        .isEqualTo(expect.worker());
                assertThat(context.getBeanNamesForType(ChunkingRuntime.class).length > 0).as(what)
                        .isEqualTo(expect.runtime());
                assertThat(context.getBeanNamesForType(ChunkingSettings.class).length > 0).as(what)
                        .isEqualTo(expect.runtime());
                assertThat(context.getBeanNamesForType(PartitionWorker.class).length > 0).as(what)
                        .isEqualTo(expect.partitionWorker());
                assertThat(context.getBean(RemoteChunking.class).isRemote()).as(what).isEqualTo(expect.remote());
            }
        }
    }
}
