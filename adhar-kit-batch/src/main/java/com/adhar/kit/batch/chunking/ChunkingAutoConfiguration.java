package com.adhar.kit.batch.chunking;

import com.adhar.kit.batch.config.BatchAutoConfiguration;
import com.adhar.kit.batch.config.BatchProperties;
import com.adhar.kit.batch.partition.OnBatchRoleCondition;
import com.adhar.kit.batch.runtime.AdharBatchRunner;
import com.adhar.kit.batch.runtime.BatchRole;
import com.adhar.kit.batch.step.AdharSteps;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.ArrayList;
import java.util.List;

/**
 * Chunking (design 0025 §5.11), when the application has Spring Batch Integration and Spring
 * Integration AMQP (optional dependencies of the kit): the {@link RemoteChunking} a job builds its
 * chunk step with, in every pod, and with {@code adhar.batch.distribution=chunked} the beans of the
 * pod's role and of no other:
 *
 * <pre>
 *                      manager                      worker
 * chunked              ChunkingManagerTransport,    ChunkWorker
 *                      StaleReplyGuard
 *                      ChunkingSettings, ChunkingRuntime (both)
 * partitioned / unset  none of these: RemoteChunking chunks locally; the remote-partitioning beans
 * </pre>
 *
 * <p>Nothing here connects to the broker at startup. A connection variable that is missing does
 * not fail the context: the runner reads {@link ChunkingSettings#problems()} and fails the pod
 * closed, exit 2 {@code chunking-connection}. Without these dependencies a chunked pod exits 2
 * ({@code unsupported}) naming them.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@AutoConfiguration(after = BatchAutoConfiguration.class)
@ConditionalOnClass(name = {"org.springframework.batch.integration.chunk.ChunkMessageChannelItemWriter",
        "org.springframework.amqp.rabbit.connection.CachingConnectionFactory"})
@ConditionalOnBooleanProperty(name = "adhar.batch.enabled", matchIfMissing = true)
@ConditionalOnBean({Job.class, JobRepository.class, BatchProperties.class})
public class ChunkingAutoConfiguration {

    /** The distribution property ({@code ADHAR_BATCH_DISTRIBUTION}). */
    static final String DISTRIBUTION = "adhar.batch.distribution";

    /**
     * @param properties  {@code adhar.batch.*}
     * @param beanFactory the application's beans: its own packages are trusted
     * @return the chunk serialization, with its allow-list
     */
    @Bean
    @ConditionalOnMissingBean
    public ChunkCodec chunkCodec(BatchProperties properties, BeanFactory beanFactory) {
        List<String> trusted = new ArrayList<>(properties.getChunking().getTrustedPackages());
        if (AutoConfigurationPackages.has(beanFactory)) {
            trusted.addAll(AutoConfigurationPackages.get(beanFactory));
        }
        return new ChunkCodec(trusted);
    }

    /**
     * @param steps       the kit's step builders
     * @param properties  {@code adhar.batch.*}
     * @param environment the role ({@code ADHAR_BATCH_ROLE}, {@code JOB_COMPLETION_INDEX})
     * @param transport   the manager's side of the queues (a chunked manager's only)
     * @return what a job builds its chunk step with
     */
    @Bean
    @ConditionalOnMissingBean
    public RemoteChunking remoteChunking(ObjectProvider<AdharSteps> steps, BatchProperties properties,
                                         Environment environment, ObjectProvider<ChunkingManagerTransport> transport) {
        return new RemoteChunking(steps, properties, OnBatchRoleCondition.effectiveRole(environment), transport);
    }

    /**
     * The beans of a chunked run's pods.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = DISTRIBUTION, havingValue = "chunked")
    static class ChunkedRunConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ChunkingSettings chunkingSettings(Environment environment) {
            return ChunkingSettings.from(environment::getProperty);
        }

        @Bean
        @ConditionalOnMissingBean
        ChunkingRuntime chunkingRuntime(ChunkingSettings settings, RemoteChunking chunking,
                                        ObjectProvider<ChunkWorker> worker) {
            return new ChunkingRuntime(settings, chunking, worker);
        }

        @Bean
        @ConditionalOnMissingBean
        @Conditional(ManagerRole.class)
        StaleReplyGuard staleReplyGuard() {
            return new StaleReplyGuard();
        }

        @Bean
        @ConditionalOnMissingBean
        @Conditional(ManagerRole.class)
        ChunkingManagerTransport chunkingManagerTransport(ChunkingSettings settings, ChunkCodec codec,
                                                          StaleReplyGuard guard) {
            return new ChunkingManagerTransport(settings, codec, guard);
        }

        @Bean
        @ConditionalOnMissingBean
        @Conditional(WorkerRole.class)
        ChunkWorker chunkWorker(ChunkingSettings settings, ChunkCodec codec, RemoteChunking chunking,
                                JobRepository jobRepository, BatchProperties properties) {
            return new ChunkWorker(settings, codec, chunking::workerStep, jobRepository,
                    properties.getChunking().getPollInterval(), properties.getShutdown().getTimeout(),
                    AdharBatchRunner.Sleeper.threadSleep());
        }
    }

    /** The pod's effective role is exactly the one named (a single pod plays neither). */
    abstract static class ExactRole extends SpringBootCondition {

        private final BatchRole role;

        ExactRole(BatchRole role) {
            this.role = role;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            BatchRole effective = OnBatchRoleCondition.effectiveRole(context.getEnvironment());
            String message = "batch role " + effective.label() + (effective == role ? " is " : " is not ") + role.label();
            return effective == role ? ConditionOutcome.match(message) : ConditionOutcome.noMatch(message);
        }
    }

    /** The manager of a chunked run. */
    static final class ManagerRole extends ExactRole {
        ManagerRole() {
            super(BatchRole.MANAGER);
        }
    }

    /** A worker of a chunked run. */
    static final class WorkerRole extends ExactRole {
        WorkerRole() {
            super(BatchRole.WORKER);
        }
    }
}
