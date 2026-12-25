package com.adhar.kit.batch.chunking;

import com.adhar.kit.batch.runtime.AdharBatchRunner;
import com.adhar.kit.batch.runtime.ExitCodes;
import com.adhar.kit.batch.runtime.RunContext;
import com.adhar.kit.batch.runtime.RunOutcome;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.item.ChunkProcessor;
import org.springframework.batch.integration.chunk.ChunkRequest;
import org.springframework.batch.integration.chunk.ChunkResponse;
import org.springframework.beans.factory.DisposableBean;

import java.io.Serializable;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * A worker pod of a remote-chunked job (design 0025 §5.11): it consumes the request queue, one
 * chunk at a time, runs each through its step's processor and writer
 * ({@link TransactionalChunkProcessor}) and answers on the reply queue, until the run is over.
 *
 * <pre>
 * a chunk arrives (prefetch 1, on a TRANSACTED channel)
 *   unreadable, or an untrusted class               dead-letter it: poison
 *   x-delivery-count at its limit (quorum queue)    dead-letter it, reply failed: it keeps killing workers
 *   no step of its name in this worker               dead-letter it, reply failed
 *   process + write, committed (one DB transaction)  reply succeeded           } published with the ack, in ONE
 *   failed, first delivery                           roll back, requeue it      } broker transaction: a worker
 *   failed, redelivered                              dead-letter it, reply failed } killed before it commits
 *                                                                                   acknowledges nothing
 * between chunks, every poll-interval:
 *   terminating                       stop consuming (the chunk in hand finishes): exit 143
 *   the identity's last execution     COMPLETED -> exit 0, ABANDONED -> exit 6; otherwise keep serving
 * </pre>
 *
 * <p><b>Acknowledged after the commit, never before.</b> The reply, a dead-lettered copy and the
 * acknowledgement are published in the broker transaction of the channel the chunk arrived on,
 * which commits only after the chunk's database transaction has: a worker killed before that leaves
 * the chunk unacknowledged and the broker gives it to another worker (as redelivered). A worker
 * killed between the two commits leaves a written chunk that runs again, which is why writers must
 * be idempotent. <b>A poison chunk is dead-lettered, not requeued for ever:</b> one requeue for a
 * transient failure, then the Queue's dead-letter queue, with the reason in the
 * {@value #REASON_HEADER} header, and a failed reply so the manager fails the step instead of
 * waiting. A chunk that kills the JVM itself is bounded only by a quorum queue's
 * {@code x-delivery-count}.</p>
 *
 * <p>The worker never declares a queue: the platform does.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Slf4j
public class ChunkWorker implements DisposableBean {

    /** Why a chunk was dead-lettered. */
    public static final String REASON_HEADER = "x-adhar-batch-dead-letter-reason";

    /** The broker's own count of deliveries (quorum queues only). */
    static final String DELIVERY_COUNT = "x-delivery-count";

    /** A chunk delivered this many times without an acknowledgement is not run again. */
    static final int MAX_DELIVERIES = 5;

    private final ChunkingSettings settings;
    private final ChunkCodec codec;
    private final Function<String, ChunkProcessor<Object>> steps;
    private final JobRepository jobRepository;
    private final Duration pollInterval;
    private final Duration shutdownTimeout;
    private final AdharBatchRunner.Sleeper sleeper;
    private final CachingConnectionFactory connectionFactory;
    private final RabbitTemplate template;
    private final AtomicInteger served = new AtomicInteger();
    private final AtomicInteger deadLettered = new AtomicInteger();
    private SimpleMessageListenerContainer consumer;

    /**
     * @param settings        the run's connection settings, already checked
     * @param codec           decodes requests and encodes replies
     * @param steps           the chunk processor of a step, by step name; {@code null} when there is none
     * @param jobRepository   the shared JobRepository: the end of the run is read from it
     * @param pollInterval    how often an idle worker looks for the end of the run
     * @param shutdownTimeout how long a terminating worker waits for the chunk in hand
     * @param sleeper         waits between polls
     */
    public ChunkWorker(ChunkingSettings settings, ChunkCodec codec, Function<String, ChunkProcessor<Object>> steps,
                       JobRepository jobRepository, Duration pollInterval, Duration shutdownTimeout,
                       AdharBatchRunner.Sleeper sleeper) {
        this.settings = settings;
        this.codec = codec;
        this.steps = steps;
        this.jobRepository = jobRepository;
        this.pollInterval = pollInterval;
        this.shutdownTimeout = shutdownTimeout;
        this.sleeper = sleeper;
        this.connectionFactory = ChunkingConnections.connectionFactory(settings, "adhar-batch-worker", false);
        this.template = new RabbitTemplate(connectionFactory);
        // On the consumer's thread this uses the channel the chunk arrived on, inside its transaction.
        template.setChannelTransacted(true);
    }

    /**
     * Serves chunks until the run is over.
     *
     * @param job        the job
     * @param parameters the run's identity, as the manager computes it
     * @param context    the run
     * @param stopping   whether the pod is terminating
     * @return how the worker's part ended
     */
    public RunOutcome serve(Job job, JobParameters parameters, RunContext context, BooleanSupplier stopping) {
        log.info("Worker {} serving the chunks of job [{}] from queue {}", context.podName(), job.getName(),
                settings.requests().queue());
        start();
        try {
            while (true) {
                if (stopping.getAsBoolean()) {
                    stop();
                    return new RunOutcome(RunOutcome.Kind.STOPPED, null, RunOutcome.SIGTERM_STATUS, null, null,
                            "worker stopped by SIGTERM after serving " + served.get() + " chunk(s); a chunk it had not "
                                    + "acknowledged goes to another worker");
                }
                JobExecution last = lastExecution(job, parameters);
                if (last != null && last.getStatus() == BatchStatus.COMPLETED) {
                    stop();
                    return new RunOutcome(RunOutcome.Kind.COMPLETED, null, ExitCodes.COMPLETED, last, null,
                            "worker served " + served.get() + " chunk(s); execution " + last.getId() + " completed");
                }
                if (last != null && last.getStatus() == BatchStatus.ABANDONED) {
                    stop();
                    return RunOutcome.abandoned(last);
                }
                sleeper.sleep(pollInterval);
            }
        } finally {
            stop();
        }
    }

    /**
     * @return chunks processed and answered (successfully or not)
     */
    public int served() {
        return served.get();
    }

    /**
     * @return chunks sent to the dead-letter queue
     */
    public int deadLettered() {
        return deadLettered.get();
    }

    /** For tests: the broker connection, to sever it as a killed pod would. */
    CachingConnectionFactory connectionFactory() {
        return connectionFactory;
    }

    synchronized void start() {
        if (consumer != null && consumer.isRunning()) {
            return;
        }
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(settings.requests().queue());
        container.setAcknowledgeMode(AcknowledgeMode.AUTO);
        container.setChannelTransacted(true);
        container.setPrefetchCount(1);
        container.setConcurrentConsumers(1);
        container.setDefaultRequeueRejected(true);
        container.setAutoDeclare(false);
        container.setShutdownTimeout(shutdownTimeout.toMillis());
        container.setMessageListener(this::onChunk);
        container.afterPropertiesSet();
        container.start();
        consumer = container;
    }

    synchronized void stop() {
        if (consumer != null) {
            consumer.stop();
            consumer = null;
        }
    }

    private void onChunk(Message message) {
        MessageProperties properties = message.getMessageProperties();
        ChunkRequest<Object> request;
        try {
            request = decode(message);
        } catch (ChunkCodec.UnreadableChunkException ex) {
            deadLetter(message, "unreadable chunk: " + ex.getMessage());
            return;
        }
        Object deliveries = properties.getHeader(DELIVERY_COUNT);
        if (deliveries instanceof Number count && count.intValue() >= MAX_DELIVERIES) {
            fail(message, request, "delivered " + count + " times without being acknowledged: it stops every worker "
                    + "that takes it");
            return;
        }
        String stepName = stepName(message, request);
        ChunkProcessor<Object> step = stepName == null ? null : steps.apply(stepName);
        if (step == null) {
            fail(message, request, "this worker has no remote-chunking step named [" + stepName + "]");
            return;
        }
        StepContribution contribution = request.getStepContribution();
        try {
            step.process(items(request), contribution);
        } catch (Exception ex) {
            if (!properties.isRedelivered()) {
                log.warn("Chunk {} of step [{}] failed and goes back to the queue once: {}: {}", request.getSequence(),
                        stepName, ex.getClass().getName(), ex.getMessage());
                throw new ChunkRetryException(ex);
            }
            log.error("Chunk {} of step [{}] failed again: dead-lettering it", request.getSequence(), stepName, ex);
            fail(message, request, ex.getClass().getName() + ": " + ex.getMessage());
            return;
        }
        reply(new ChunkResponse(true, request.getSequence(), request.getJobInstanceId(), contribution), stepName);
        served.incrementAndGet();
    }

    @SuppressWarnings("unchecked")
    private static org.springframework.batch.infrastructure.item.Chunk<Object> items(ChunkRequest<Object> request) {
        return (org.springframework.batch.infrastructure.item.Chunk<Object>) request.getItems();
    }

    @SuppressWarnings("unchecked")
    private ChunkRequest<Object> decode(Message message) {
        return codec.decode(message.getBody(), ChunkRequest.class);
    }

    private static String stepName(Message message, ChunkRequest<?> request) {
        Object header = message.getMessageProperties().getHeader(ChunkingManagerTransport.STEP_HEADER);
        if (header != null) {
            return header.toString();
        }
        StepContribution contribution = request.getStepContribution();
        return contribution == null || contribution.getStepExecution() == null ? null
                : contribution.getStepExecution().getStepName();
    }

    /** A poison chunk: dead-lettered, and the manager told, both with the acknowledgement. */
    private void fail(Message message, ChunkRequest<?> request, String reason) {
        deadLetter(message, reason);
        reply(new ChunkResponse(false, request.getSequence(), request.getJobInstanceId(), request.getStepContribution(),
                "chunk " + request.getSequence() + " was dead-lettered to " + settings.requests().deadLetterQueue()
                        + ": " + reason), stepName(message, request));
        served.incrementAndGet();
    }

    private void deadLetter(Message message, String reason) {
        MessageProperties properties = message.getMessageProperties();
        MessageProperties copy = new MessageProperties();
        copy.setContentType(properties.getContentType());
        copy.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.getHeaders().forEach(copy::setHeader);
        copy.setHeader(REASON_HEADER, reason);
        copy.setHeader("x-adhar-batch-original-queue", settings.requests().queue());
        template.send("", settings.requests().deadLetterQueue(), new Message(message.getBody(), copy));
        deadLettered.incrementAndGet();
        log.error("Dead-lettered a chunk to {}: {}", settings.requests().deadLetterQueue(), reason);
    }

    private void reply(ChunkResponse response, String stepName) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(ChunkCodec.CONTENT_TYPE);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        if (stepName != null) {
            properties.setHeader(ChunkingManagerTransport.STEP_HEADER, stepName);
        }
        properties.setHeader(ChunkingManagerTransport.SEQUENCE_HEADER, response.getSequence());
        template.send(settings.replies().publishExchange(), settings.replies().publishRoutingKey(),
                new Message(codec.encode((Serializable) response), properties));
    }

    private JobExecution lastExecution(Job job, JobParameters parameters) {
        JobInstance instance = jobRepository.getJobInstance(job.getName(), parameters);
        return instance == null ? null : jobRepository.getLastJobExecution(instance);
    }

    @Override
    public void destroy() {
        stop();
        connectionFactory.destroy();
    }

    /** A first failure: the listener container rolls the broker transaction back and requeues the chunk. */
    static final class ChunkRetryException extends RuntimeException {

        ChunkRetryException(Exception cause) {
            super(cause.getClass().getName() + ": " + cause.getMessage(), cause);
        }
    }
}
