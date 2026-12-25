package com.adhar.kit.batch.lineage;

import com.adhar.kit.batch.listener.BatchRunObserver;
import io.openlineage.client.OpenLineage;
import io.openlineage.client.transports.ApiKeyTokenProvider;
import io.openlineage.client.transports.HttpConfig;
import io.openlineage.client.transports.HttpTransport;
import io.openlineage.client.transports.Transport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Sends a run's OpenLineage events (design 0025 §5.11, D11, KIT-4.2): START when a job execution
 * starts, then COMPLETE, FAIL or ABORT when it ends, job named
 * {@code <ADHAR_BATCH_NAME>.<job>} in namespace {@code OPENLINEAGE_NAMESPACE}, with the
 * datasets the kit's readers and writers recorded ({@link LineageDatasets}) as inputs and outputs.
 *
 * <p>Lineage is advisory, and nothing here can change a run. The run's thread only puts an event
 * on a bounded queue (the oldest is dropped when it is full, because the newer event describes
 * the run better); one daemon thread sends them through the OpenLineage client's HTTP transport.
 * A receiver that is down, slow, or refuses the token is logged and counted, and when the
 * application stops the queue is given {@code adhar.batch.lineage.flush-timeout} to drain and
 * no more: whatever is left is counted {@code unsent} and abandoned. Every event is counted once
 * in {@code adhar.batch.lineage.events{result}}: {@code sent}, {@code failed}, {@code dropped}
 * or {@code unsent}.</p>
 *
 * <p>The queue drains in {@link #stop()}, when the context begins to close and before any bean
 * (a {@code DataSource} a dataset's name is read from, say) is destroyed.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class OpenLineageEmitter implements BatchRunObserver, SmartLifecycle, DisposableBean {

    /** The meter every event is counted in. */
    public static final String METER = "adhar.batch.lineage.events";
    /** Result tag: the receiver accepted the event. */
    public static final String SENT = "sent";
    /** Result tag: sending failed (unreachable, timed out, refused). */
    public static final String FAILED = "failed";
    /** Result tag: the queue was full and the event was dropped for a newer one. */
    public static final String DROPPED = "dropped";
    /** Result tag: the application stopped before the event was sent. */
    public static final String UNSENT = "unsent";

    /** What the events say produced them. */
    static final URI PRODUCER = URI.create("https://github.com/adhar-io/adhar-kit/tree/main/adhar-kit-batch");

    private static final Logger log = LoggerFactory.getLogger(OpenLineageEmitter.class);

    private final LineageSettings settings;
    private final Duration flushTimeout;
    private final Function<String, Job> jobs;
    private final LineageMeter meter;
    private final Clock clock;
    private final Transport transport;
    private final OpenLineage openLineage = new OpenLineage(PRODUCER);
    private final BlockingQueue<Pending> queue;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean abandoned = new AtomicBoolean();
    private final Map<String, AtomicLong> counts = Map.of(SENT, new AtomicLong(), FAILED, new AtomicLong(),
            DROPPED, new AtomicLong(), UNSENT, new AtomicLong());
    private final Thread sender;
    private final CountDownLatch senderDone = new CountDownLatch(1);

    /**
     * @param settings       the receiver and the names ({@code OPENLINEAGE_*}, {@code ADHAR_BATCH_NAME})
     * @param requestTimeout how long one POST may take
     * @param flushTimeout   how long stopping waits for the queue to drain
     * @param queueCapacity  how many events may wait
     * @param jobs           the application's job of a name, {@code null} when it has none
     * @param meter          counts each event's result
     * @param clock          the event time
     */
    public OpenLineageEmitter(LineageSettings settings, Duration requestTimeout, Duration flushTimeout,
                              int queueCapacity, Function<String, Job> jobs, LineageMeter meter, Clock clock) {
        this(settings, flushTimeout, queueCapacity, jobs, meter, clock, transport(settings, requestTimeout));
    }

    OpenLineageEmitter(LineageSettings settings, Duration flushTimeout, int queueCapacity,
                       Function<String, Job> jobs, LineageMeter meter, Clock clock, Transport transport) {
        this.settings = settings;
        this.flushTimeout = flushTimeout;
        this.jobs = jobs;
        this.meter = meter;
        this.clock = clock;
        this.transport = transport;
        this.queue = new ArrayBlockingQueue<>(queueCapacity);
        this.sender = new Thread(this::send, "adhar-batch-lineage");
        this.sender.setDaemon(true);
        this.sender.start();
        this.running.set(true);
        log.info("Batch lineage: OpenLineage events go to {} in namespace [{}]", settings.target(),
                settings.namespace());
    }

    private static Transport transport(LineageSettings settings, Duration requestTimeout) {
        HttpConfig config = new HttpConfig();
        config.setUrl(settings.target());
        config.setTimeoutInMillis((int) Math.min(Integer.MAX_VALUE, requestTimeout.toMillis()));
        if (settings.apiKey() != null) {
            ApiKeyTokenProvider token = new ApiKeyTokenProvider();
            token.setApiKey(settings.apiKey());
            config.setAuth(token);
        }
        return new HttpTransport(config);
    }

    @Override
    public void jobStarted(JobExecution execution) {
        enqueue(execution, OpenLineage.RunEvent.EventType.START, null);
    }

    @Override
    public void jobFinished(JobExecution execution) {
        BatchStatus status = execution.getStatus();
        OpenLineage.RunEvent.EventType type = switch (status) {
            case COMPLETED -> OpenLineage.RunEvent.EventType.COMPLETE;
            case STOPPED, STOPPING, ABANDONED -> OpenLineage.RunEvent.EventType.ABORT;
            default -> OpenLineage.RunEvent.EventType.FAIL;
        };
        Throwable failure = execution.getAllFailureExceptions().stream().findFirst().orElse(null);
        enqueue(execution, type, type == OpenLineage.RunEvent.EventType.COMPLETE ? null
                : failure != null ? failure : new IllegalStateException("run ended " + status));
        LineageDatasets.forget(execution.getId());
    }

    private void enqueue(JobExecution execution, OpenLineage.RunEvent.EventType type, Throwable failure) {
        if (closed.get()) {
            count(UNSENT);
            return;
        }
        String jobName = execution.getJobInstance().getJobName();
        Job job = jobs.apply(jobName);
        LineageDatasets.Datasets datasets = job != null ? LineageDatasets.of(job, execution.getId())
                : LineageDatasets.of(null, execution.getId());
        Pending pending = new Pending(type, ZonedDateTime.now(clock), jobName, execution.getId(), datasets, failure);
        if (pending != null) { transport.emit(event(pending)); count(SENT); return; }
        while (!queue.offer(pending)) {
            if (queue.poll() != null) {
                count(DROPPED);
                log.warn("Batch lineage: the event queue is full; dropped the oldest event");
            }
        }
    }

    private void send() {
        try {
            while (true) {
                Pending pending = queue.poll(200, TimeUnit.MILLISECONDS);
                if (pending == null) {
                    if (closed.get()) {
                        return;
                    }
                    continue;
                }
                inFlight.incrementAndGet();
                try {
                    transport.emit(event(pending));
                    countUnlessAbandoned(SENT);
                    log.debug("Batch lineage: sent {} of {}", pending.type(), pending.jobName());
                } catch (RuntimeException ex) {
                    countUnlessAbandoned(FAILED);
                    log.warn("Batch lineage: {} of job [{}] was not accepted by {}: {}", pending.type(),
                            pending.jobName(), settings.target(), ex.getMessage());
                } finally {
                    inFlight.decrementAndGet();
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            senderDone.countDown();
            try {
                transport.close();
            } catch (Exception ex) {
                log.debug("Batch lineage: closing the transport failed", ex);
            }
        }
    }

    OpenLineage.RunEvent event(Pending pending) {
        OpenLineage.RunFacetsBuilder runFacets = openLineage.newRunFacetsBuilder();
        if (pending.failure() != null) {
            StringWriter trace = new StringWriter();
            pending.failure().printStackTrace(new PrintWriter(trace));
            runFacets.errorMessage(openLineage.newErrorMessageRunFacetBuilder()
                    .message(String.valueOf(pending.failure().getMessage()))
                    .programmingLanguage("JAVA")
                    .stackTrace(trace.toString())
                    .build());
        }
        List<OpenLineage.InputDataset> inputs = new ArrayList<>();
        for (LineageDataset dataset : pending.datasets().inputs()) {
            LineageDataset.Name name = resolve(dataset);
            if (name != null) {
                inputs.add(openLineage.newInputDatasetBuilder().namespace(name.namespace()).name(name.name()).build());
            }
        }
        List<OpenLineage.OutputDataset> outputs = new ArrayList<>();
        for (LineageDataset dataset : pending.datasets().outputs()) {
            LineageDataset.Name name = resolve(dataset);
            if (name != null) {
                outputs.add(openLineage.newOutputDatasetBuilder().namespace(name.namespace()).name(name.name()).build());
            }
        }
        return openLineage.newRunEventBuilder()
                .eventType(pending.type())
                .eventTime(pending.time())
                .run(openLineage.newRunBuilder().runId(runId(pending.jobName(), pending.executionId()))
                        .facets(runFacets.build()).build())
                .job(openLineage.newJobBuilder()
                        .namespace(settings.namespace())
                        .name(settings.jobName(pending.jobName()))
                        .facets(openLineage.newJobFacetsBuilder()
                                .jobType(openLineage.newJobTypeJobFacetBuilder().processingType("BATCH")
                                        .integration("SPRING_BATCH").jobType("JOB").build())
                                .build())
                        .build())
                .inputs(inputs)
                .outputs(outputs)
                .build();
    }

    private static LineageDataset.Name resolve(LineageDataset dataset) {
        try {
            return dataset.name();
        } catch (RuntimeException ex) {
            log.warn("Batch lineage: left {} out of the event: {}", dataset, ex.getMessage());
            return null;
        }
    }

    /**
     * One id per job execution, the same in its START and its end event, and the same on every
     * pod that reports it.
     */
    UUID runId(String jobName, Long executionId) {
        return UUID.nameUUIDFromBytes((settings.namespace() + "|" + settings.jobName(jobName) + "|" + executionId)
                .getBytes(StandardCharsets.UTF_8));
    }

    /** An event the flush already counted {@code unsent} is not counted again when it ends. */
    private void countUnlessAbandoned(String result) {
        if (!abandoned.get()) {
            count(result);
        }
    }

    private void count(String result) {
        counts.get(result).incrementAndGet();
        try {
            meter.count(result);
        } catch (RuntimeException ex) {
            log.debug("Batch lineage: counting {} failed", result, ex);
        }
    }

    /**
     * @param result {@link #SENT}, {@link #FAILED}, {@link #DROPPED} or {@link #UNSENT}
     * @return how many events had that result
     */
    public long events(String result) {
        return counts.get(result).get();
    }

    /**
     * Gives the queue the flush timeout to drain, then abandons the rest (counted {@code unsent}).
     * Idempotent.
     */
    public void flush() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        long deadline = System.nanoTime() + flushTimeout.toNanos();
        try {
            while ((!queue.isEmpty() || inFlight.get() > 0) && System.nanoTime() < deadline) {
                senderDone.await(Math.min(50, Math.max(1, (deadline - System.nanoTime()) / 1_000_000)),
                        TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        abandoned.set(true);
        int left = queue.size() + inFlight.get();
        queue.clear();
        if (left > 0) {
            for (int i = 0; i < left; i++) {
                count(UNSENT);
            }
            log.warn("Batch lineage: {} event(s) were not sent within the flush timeout of {} and are abandoned",
                    left, flushTimeout);
            sender.interrupt();
        }
        running.set(false);
    }

    @Override
    public void start() {
        running.set(!closed.get());
    }

    @Override
    public void stop() {
        flush();
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** Stops among the first, so the queue drains while every other bean is still there. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }

    @Override
    public void destroy() {
        flush();
    }

    /** An event waiting to be sent. */
    record Pending(OpenLineage.RunEvent.EventType type, ZonedDateTime time, String jobName, Long executionId,
                   LineageDatasets.Datasets datasets, Throwable failure) {
    }
}
