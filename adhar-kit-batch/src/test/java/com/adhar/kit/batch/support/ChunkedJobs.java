package com.adhar.kit.batch.support;

import com.adhar.kit.batch.chunking.RemoteChunking;
import com.adhar.kit.batch.reader.KeysetPagingItemReaderBuilder;
import com.adhar.kit.batch.writer.PostgresUpsertItemWriterBuilder;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcPagingItemReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A remote-chunked job for the chunking tests: the manager reads {@code SOURCE_ITEMS} by key, the
 * workers stamp each id with their name and upsert it into {@code CHUNKED_ITEMS}. The JVM-wide
 * {@link Hooks} let a test slow the workers down, poison an item, or kill a worker at a chosen
 * moment of a chunk.
 */
@Configuration(proxyBeanMethods = false)
public class ChunkedJobs {

    /** The job. */
    public static final String JOB = "chunkedJob";
    /** Its remote-chunking step. */
    public static final String STEP = "chunkedStep";
    /** Items per chunk. */
    public static final int CHUNK = 5;

    @Bean
    JdbcPagingItemReader<Long> chunkedReader(DataSource dataSource) {
        return KeysetPagingItemReaderBuilder.<Long>of(dataSource, (row, index) -> row.getLong("ID"))
                .name("chunkedReader").select("ID").from("SOURCE_ITEMS").key("ID").pageSize(10).build();
    }

    @Bean
    ItemProcessor<Long, Map<String, Object>> chunkedProcessor(@Value("${test.worker:local}") String worker) {
        return id -> Hooks.process(worker, id);
    }

    @Bean
    ItemWriter<Map<String, Object>> chunkedWriter(DataSource dataSource) {
        return PostgresUpsertItemWriterBuilder.<Map<String, Object>>into(dataSource, "CHUNKED_ITEMS")
                .columns("ID", "WORKER").conflictOn("ID").columnMapped().build();
    }

    @Bean
    Job chunkedJob(JobRepository jobRepository, RemoteChunking chunking, JdbcPagingItemReader<Long> chunkedReader,
                   ItemProcessor<Long, Map<String, Object>> chunkedProcessor,
                   ItemWriter<Map<String, Object>> chunkedWriter) {
        return new JobBuilder(JOB, jobRepository).start(chunking.<Long, Map<String, Object>>step(STEP, CHUNK)
                .reader(chunkedReader).processor(chunkedProcessor).writer(chunkedWriter).build()).build();
    }

    /** What the workers do besides their work, set by a test, reset before each. */
    public static final class Hooks {

        /** How often each id was processed, by any worker, committed or not. */
        public static final Map<Long, AtomicInteger> PROCESSED = new ConcurrentHashMap<>();
        /** Milliseconds each item takes. */
        public static final AtomicLong ITEM_MILLIS = new AtomicLong();
        /** An id whose processing always fails; -1 for none. */
        public static final AtomicLong POISON = new AtomicLong(-1);
        /** Called in the chunk's transaction while the given worker processes the given id. */
        public static final AtomicReference<Hook> DURING = new AtomicReference<>();
        /** Called right after the chunk's database transaction committed. */
        public static final AtomicReference<Hook> AFTER_COMMIT = new AtomicReference<>();

        private Hooks() {
        }

        public static void reset() {
            PROCESSED.clear();
            ITEM_MILLIS.set(0);
            POISON.set(-1);
            DURING.set(null);
            AFTER_COMMIT.set(null);
        }

        /** @return the ids processed more than once */
        public static List<Long> reprocessed() {
            return PROCESSED.entrySet().stream().filter(entry -> entry.getValue().get() > 1).map(Map.Entry::getKey)
                    .sorted().toList();
        }

        static Map<String, Object> process(String worker, long id) throws Exception {
            PROCESSED.computeIfAbsent(id, key -> new AtomicInteger()).incrementAndGet();
            long millis = ITEM_MILLIS.get();
            if (millis > 0) {
                Thread.sleep(millis);
            }
            if (POISON.get() == id) {
                throw new IllegalStateException("item " + id + " is poison");
            }
            Hook during = DURING.get();
            if (during != null) {
                during.on(worker, id);
            }
            Hook after = AFTER_COMMIT.get();
            if (after != null && TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        try {
                            after.on(worker, id);
                        } catch (Exception ex) {
                            throw new IllegalStateException(ex);
                        }
                    }
                });
            }
            return Map.of("ID", id, "WORKER", worker);
        }
    }

    /** A test's hook. */
    @FunctionalInterface
    public interface Hook {
        void on(String worker, long id) throws Exception;
    }
}
