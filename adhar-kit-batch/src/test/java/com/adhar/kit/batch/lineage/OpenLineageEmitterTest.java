package com.adhar.kit.batch.lineage;

import io.openlineage.client.OpenLineage;
import io.openlineage.client.transports.Transport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** What the emitter sends and what it never does to a run (design 0025 §5.11, D11). */
class OpenLineageEmitterTest {

    private static final LineageSettings SETTINGS = new LineageSettings("http://om:8585", null, "adhar/acme/core/dev",
            null, "nightly-orders");

    /** A transport that records, fails, or hangs. */
    static final class FakeTransport extends Transport {

        final List<OpenLineage.RunEvent> events = new CopyOnWriteArrayList<>();
        volatile RuntimeException failure;
        volatile CountDownLatch hang;

        @Override
        public void emit(OpenLineage.RunEvent event) {
            CountDownLatch latch = hang;
            if (latch != null) {
                try {
                    latch.await();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
            if (failure != null) {
                throw failure;
            }
            events.add(event);
        }

        @Override
        public void emit(OpenLineage.DatasetEvent event) {
        }

        @Override
        public void emit(OpenLineage.JobEvent event) {
        }
    }

    private final Map<String, AtomicLong> meter = new ConcurrentHashMap<>();

    private OpenLineageEmitter emitter(FakeTransport transport, Duration flush, int capacity) {
        return new OpenLineageEmitter(SETTINGS, flush, capacity, name -> null,
                result -> meter.computeIfAbsent(result, key -> new AtomicLong()).incrementAndGet(), Clock.systemUTC(),
                transport);
    }

    private static JobExecution execution(long id, BatchStatus status) {
        JobExecution execution = new JobExecution(id, new JobInstance(id, "ordersJob"), new JobParameters());
        execution.setStatus(status);
        if (status == BatchStatus.FAILED) {
            execution.addFailureException(new IllegalStateException("the source table is gone"));
        }
        return execution;
    }

    @Test
    @DisplayName("START, then COMPLETE / FAIL / ABORT by the run's status, one run id per execution, the job named "
            + "<ADHAR_BATCH_NAME>.<job> in OPENLINEAGE_NAMESPACE")
    void event_types_and_names() {
        FakeTransport transport = new FakeTransport();
        OpenLineageEmitter emitter = emitter(transport, Duration.ofSeconds(5), 16);
        Map<BatchStatus, OpenLineage.RunEvent.EventType> expected = Map.of(
                BatchStatus.COMPLETED, OpenLineage.RunEvent.EventType.COMPLETE,
                BatchStatus.FAILED, OpenLineage.RunEvent.EventType.FAIL,
                BatchStatus.STOPPED, OpenLineage.RunEvent.EventType.ABORT,
                BatchStatus.ABANDONED, OpenLineage.RunEvent.EventType.ABORT);
        long id = 1;
        for (Map.Entry<BatchStatus, OpenLineage.RunEvent.EventType> entry : expected.entrySet()) {
            transport.events.clear();
            JobExecution execution = execution(id++, BatchStatus.STARTED);
            emitter.jobStarted(execution);
            execution.setStatus(entry.getKey());
            if (entry.getKey() == BatchStatus.FAILED) {
                execution.addFailureException(new IllegalStateException("the source table is gone"));
            }
            emitter.jobFinished(execution);
            await().atMost(Duration.ofSeconds(5)).until(() -> transport.events.size() == 2);

            OpenLineage.RunEvent start = transport.events.get(0);
            OpenLineage.RunEvent end = transport.events.get(1);
            assertThat(start.getEventType()).isEqualTo(OpenLineage.RunEvent.EventType.START);
            assertThat(end.getEventType()).as("%s", entry.getKey()).isEqualTo(entry.getValue());
            assertThat(end.getRun().getRunId()).isEqualTo(start.getRun().getRunId());
            assertThat(end.getJob().getNamespace()).isEqualTo("adhar/acme/core/dev");
            assertThat(end.getJob().getName()).isEqualTo("nightly-orders.ordersJob");
            if (entry.getKey() == BatchStatus.FAILED) {
                assertThat(end.getRun().getFacets().getErrorMessage().getMessage()).isEqualTo("the source table is gone");
            }
        }
        emitter.flush();
        assertThat(emitter.events(OpenLineageEmitter.SENT)).isEqualTo(8);
        assertThat(meter.get("sent")).hasValue(8);
    }

    @Test
    @DisplayName("a receiver that refuses every event: counted failed, nothing thrown at the run")
    void refused() {
        FakeTransport transport = new FakeTransport();
        transport.failure = new IllegalStateException("401 Unauthorized");
        OpenLineageEmitter emitter = emitter(transport, Duration.ofSeconds(5), 16);
        JobExecution execution = execution(1, BatchStatus.STARTED);
        emitter.jobStarted(execution);
        execution.setStatus(BatchStatus.COMPLETED);
        emitter.jobFinished(execution);
        emitter.flush();

        assertThat(emitter.events(OpenLineageEmitter.FAILED)).isEqualTo(2);
        assertThat(meter.get("failed")).hasValue(2);
        assertThat(emitter.events(OpenLineageEmitter.SENT)).isZero();
    }

    @Test
    @DisplayName("a receiver that hangs: stopping waits the flush timeout and no longer, and the rest is counted unsent "
            + "once")
    void hung() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.hang = new CountDownLatch(1);
        OpenLineageEmitter emitter = emitter(transport, Duration.ofMillis(500), 16);
        JobExecution execution = execution(1, BatchStatus.STARTED);
        long before = System.nanoTime();
        emitter.jobStarted(execution);
        execution.setStatus(BatchStatus.COMPLETED);
        emitter.jobFinished(execution);
        assertThat(Duration.ofNanos(System.nanoTime() - before)).as("the run's thread never waits")
                .isLessThan(Duration.ofMillis(200));

        long flushing = System.nanoTime();
        emitter.flush();
        Duration flushed = Duration.ofNanos(System.nanoTime() - flushing);

        assertThat(flushed).isBetween(Duration.ofMillis(400), Duration.ofMillis(1500));
        assertThat(emitter.events(OpenLineageEmitter.UNSENT)).isEqualTo(2);
        transport.hang.countDown();
        TimeUnit.MILLISECONDS.sleep(300);
        assertThat(emitter.events(OpenLineageEmitter.SENT) + emitter.events(OpenLineageEmitter.FAILED))
                .as("an abandoned event is not counted twice").isZero();
        assertThat(emitter.isRunning()).isFalse();
    }

    @Test
    @DisplayName("a full queue drops its oldest event for the newest, and counts it")
    void bounded() throws Exception {
        FakeTransport transport = new FakeTransport();
        transport.hang = new CountDownLatch(1);
        OpenLineageEmitter emitter = emitter(transport, Duration.ofSeconds(5), 2);
        emitter.jobStarted(execution(1, BatchStatus.STARTED));
        await().atMost(Duration.ofSeconds(5)).until(() -> transport.hang.getCount() == 1 && queueTaken(emitter));
        for (long id = 2; id <= 5; id++) {
            emitter.jobStarted(execution(id, BatchStatus.STARTED));
        }
        assertThat(emitter.events(OpenLineageEmitter.DROPPED)).isEqualTo(2);
        transport.hang.countDown();
        emitter.flush();
        assertThat(transport.events).extracting(event -> event.getRun().getRunId())
                .as("the first (in flight) and the two newest").hasSize(3)
                .containsExactly(emitter.runId("ordersJob", 1L), emitter.runId("ordersJob", 4L),
                        emitter.runId("ordersJob", 5L));
    }

    /** The sender has taken the first event off the queue and is stuck in the transport. */
    private static boolean queueTaken(OpenLineageEmitter emitter) throws Exception {
        java.lang.reflect.Field queue = OpenLineageEmitter.class.getDeclaredField("queue");
        queue.setAccessible(true);
        return ((java.util.Collection<?>) queue.get(emitter)).isEmpty();
    }
}
