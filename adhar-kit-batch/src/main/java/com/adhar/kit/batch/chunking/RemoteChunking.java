package com.adhar.kit.batch.chunking;

import com.adhar.kit.batch.config.BatchProperties;
import com.adhar.kit.batch.lineage.LineageDatasets;
import com.adhar.kit.batch.runtime.BatchRole;
import com.adhar.kit.batch.step.AdharChunkStepBuilder;
import com.adhar.kit.batch.step.AdharSteps;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.step.ListableStepLocator;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.item.ChunkOrientedStep;
import org.springframework.batch.core.step.item.ChunkProcessor;
import org.springframework.batch.core.step.item.ChunkTaskExecutorItemWriter;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemReader;
import org.springframework.batch.infrastructure.item.ItemStream;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.support.transaction.ResourcelessTransactionManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.util.Assert;

import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Remote chunking (design 0025 §5.11, Phase 4): the manager pod reads, and worker pods process and
 * write, each chunk travelling as a message through the run's two RabbitMQ queues. Use it when a
 * job is bound by processing or writing, not reading, and cannot be split by key (otherwise remote
 * partitioning, §5.10, scales further and restarts more precisely).
 *
 * <pre>{@code
 * @Bean
 * @AdharBatchJob(parameters = @JobParam(name = "businessDate", type = ParamType.DATE, source = ParamSource.SCHEDULE))
 * Job scoreJob(JobRepository jobRepository, RemoteChunking chunking, ItemReader<Account> reader,
 *              ItemProcessor<Account, Score> scorer, ItemWriter<Score> upsert) {
 *     return new JobBuilder("scoreJob", jobRepository).start(chunking.<Account, Score>step("scoreStep")
 *             .reader(reader).processor(scorer).writer(upsert).build()).build();
 * }
 * }</pre>
 *
 * <p>The job is defined in every role, with all three parts; what {@link Builder#build()} builds
 * depends on the pod ({@code ADHAR_BATCH_DISTRIBUTION}, {@code ADHAR_BATCH_ROLE}, {@code indexed}
 * resolved by {@code JOB_COMPLETION_INDEX}):</p>
 *
 * <ul>
 *   <li>{@code chunked} + {@code manager}: a chunk step that READS, and sends each chunk to the request
 *       queue ({@link ChunkRequestWriter}): throttled to {@code adhar.batch.chunking.throttle-limit}
 *       chunks in flight, failing after {@code adhar.batch.chunking.timeout} without replies, counting
 *       only the replies of its own execution ({@link StaleReplyGuard}).</li>
 *   <li>{@code chunked} + {@code worker}: a placeholder that refuses to execute; the worker serves the
 *       step's processor and writer ({@link ChunkWorker}) instead of starting the job.</li>
 *   <li>anything else (a local run, a test, a service, the local profile): Batch 6 <b>local
 *       chunking</b>, the same split in one process: the step reads, and
 *       {@code adhar.batch.chunking.local-threads} threads process and write the chunks
 *       ({@link ChunkTaskExecutorItemWriter}).</li>
 * </ul>
 *
 * <p>In both distributed forms a chunk is processed and written in its own transaction, apart from
 * the reader's: its items must be {@code Serializable} (remote), the processor and writer
 * thread-safe and stateless across chunks, and the writer idempotent (an upsert, staged S3 parts),
 * because a restart reads on from the reader state the manager committed, and a chunk a worker wrote
 * whose reply was lost is written again. Chunked steps of one job run one after another, never in a
 * split.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class RemoteChunking {

    /** Prefix of the local-chunking threads' names. */
    public static final String THREAD_PREFIX = "batch-chunk-";

    private final ObjectProvider<AdharSteps> steps;
    private final BatchProperties properties;
    private final BatchRole role;
    private final boolean remote;
    private final ObjectProvider<ChunkingManagerTransport> transport;
    private final Set<String> managerSteps = ConcurrentHashMap.newKeySet();
    private final Map<String, ChunkProcessor<Object>> workerSteps = new ConcurrentHashMap<>();

    /**
     * @param steps      the kit's step builders
     * @param properties {@code adhar.batch.*}
     * @param role       the pod's effective role
     * @param transport  the manager's side of the queues (a chunked manager's only)
     */
    public RemoteChunking(ObjectProvider<AdharSteps> steps, BatchProperties properties, BatchRole role,
                          ObjectProvider<ChunkingManagerTransport> transport) {
        this.steps = steps;
        this.properties = properties;
        this.role = role;
        this.remote = properties.getDistribution() == BatchProperties.Distribution.CHUNKED
                && (role == BatchRole.MANAGER || role == BatchRole.WORKER);
        this.transport = transport;
    }

    /**
     * @return the role this pod plays
     */
    public BatchRole role() {
        return role;
    }

    /**
     * @return whether steps are distributed over the queues ({@code chunked} manager or worker), not
     *         chunked locally
     */
    public boolean isRemote() {
        return remote;
    }

    /**
     * @param name the step's name, unique within its job
     * @param <I>  the type read (and sent to the workers)
     * @param <O>  the type written
     * @return a builder with {@code adhar.batch.chunk.size} items per chunk
     */
    public <I, O> Builder<I, O> step(String name) {
        return step(name, properties.getChunk().getSize());
    }

    /**
     * @param name      the step's name, unique within its job
     * @param chunkSize items per chunk: per message, and per worker transaction
     * @param <I>       the type read (and sent to the workers)
     * @param <O>       the type written
     * @return a builder
     */
    public <I, O> Builder<I, O> step(String name, int chunkSize) {
        Assert.hasText(name, "a step needs a name");
        Assert.isTrue(chunkSize > 0, "chunkSize must be positive");
        return new Builder<>(name, chunkSize);
    }

    /**
     * @param job  a job
     * @param role the pod's effective role
     * @return whether the job has a remote-chunking step this pod plays in that role
     */
    public boolean distributes(Job job, BatchRole role) {
        if (!(job instanceof ListableStepLocator locator)) {
            return false;
        }
        Set<String> names = role == BatchRole.WORKER ? workerSteps.keySet() : managerSteps;
        return locator.getStepNames().stream().anyMatch(names::contains);
    }

    /**
     * @param stepName a step's name
     * @return what a worker runs for one of its chunks, {@code null} when this pod has no such step
     */
    public ChunkProcessor<Object> workerStep(String stepName) {
        return workerSteps.get(stepName);
    }

    /**
     * One chunk step: reader, processor, writer, and the step's own extras.
     *
     * @param <I> the type read
     * @param <O> the type written
     */
    public final class Builder<I, O> {

        private final String name;
        private final int chunkSize;
        private ItemReader<? extends I> reader;
        private ItemProcessor<? super I, ? extends O> processor;
        private ItemWriter<? super O> writer;
        private Consumer<AdharChunkStepBuilder<I, I>> customizer = builder -> { };

        private Builder(String name, int chunkSize) {
            this.name = name;
            this.chunkSize = chunkSize;
        }

        /**
         * @param reader runs on the manager (or the local step)
         * @return this builder
         */
        public Builder<I, O> reader(ItemReader<? extends I> reader) {
            this.reader = reader;
            return this;
        }

        /**
         * @param processor runs on the workers (or the local threads); {@code null} returned filters an item
         * @return this builder
         */
        public Builder<I, O> processor(ItemProcessor<? super I, ? extends O> processor) {
            this.processor = processor;
            return this;
        }

        /**
         * @param writer runs on the workers (or the local threads), once per chunk, in its transaction;
         *               must be idempotent
         * @return this builder
         */
        public Builder<I, O> writer(ItemWriter<? super O> writer) {
            this.writer = writer;
            return this;
        }

        /**
         * @param customizer adds to the READING step (listeners, streams, a start limit, control totals of
         *                   reads); not called on a worker
         * @return this builder
         */
        public Builder<I, O> customize(Consumer<AdharChunkStepBuilder<I, I>> customizer) {
            this.customizer = customizer;
            return this;
        }

        /**
         * @return the step this pod plays
         */
        public Step build() {
            Assert.notNull(reader, "Step [" + name + "] needs a reader");
            Assert.notNull(writer, "Step [" + name + "] needs a writer");
            AdharSteps kit = steps.getObject();
            TransactionalChunkProcessor<I, O> work = new TransactionalChunkProcessor<>(processor, writer,
                    kit.getTransactionManager());
            Step step;
            if (remote && role == BatchRole.WORKER) {
                register(work);
                step = workerPlaceholder(kit);
            } else if (remote) {
                ChunkingManagerTransport queues = transport.getIfAvailable();
                if (queues == null) {
                    throw new IllegalStateException("Step [" + name + "] is the manager of a chunked run, but there is "
                            + "no chunking transport: adhar.batch.distribution=chunked needs ADHAR_BATCH_CHUNKING_*");
                }
                AdharChunkStepBuilder<I, I> builder = kit.<I, I>chunk(name, chunkSize).reader(reader)
                        .writer(new ChunkRequestWriter<>(queues, properties.getChunking().getTimeout(),
                                properties.getChunking().getThrottleLimit(), Clock.systemUTC()));
                customizer.accept(builder);
                step = builder.build();
                managerSteps.add(name);
            } else {
                int threads = properties.getChunking().getLocalThreads() != null
                        ? properties.getChunking().getLocalThreads() : Runtime.getRuntime().availableProcessors();
                SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor(THREAD_PREFIX);
                executor.setConcurrencyLimit(threads);
                AdharChunkStepBuilder<I, I> builder = kit.<I, I>chunk(name, chunkSize).reader(reader)
                        .writer(new ChunkTaskExecutorItemWriter<>(work, executor));
                customizer.accept(builder);
                ChunkOrientedStep<I, I> local = builder.build();
                // The writer runs on the step's threads, not as the step's writer: open and close it with the step.
                if (writer instanceof ItemStream stream) {
                    local.registerItemStream(stream);
                }
                step = local;
            }
            LineageDatasets.step(step, reader, writer);
            return step;
        }

        @SuppressWarnings("unchecked")
        private void register(TransactionalChunkProcessor<I, O> work) {
            workerSteps.put(name, (ChunkProcessor<Object>) (ChunkProcessor<?>) work);
        }

        private Step workerPlaceholder(AdharSteps kit) {
            return new StepBuilder(name, kit.getJobRepository()).tasklet((contribution, context) -> {
                throw new IllegalStateException("Step [" + name + "] is the reading side of a remote-chunked job and "
                        + "this pod is a worker (ADHAR_BATCH_ROLE): a worker serves chunks and never runs the manager");
            }, new ResourcelessTransactionManager()).build();
        }
    }
}
