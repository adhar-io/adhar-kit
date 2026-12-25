package com.adhar.kit.batch.support;

import com.adhar.kit.batch.reader.KeysetPagingItemReaderBuilder;
import com.adhar.kit.batch.step.AdharSteps;
import com.adhar.kit.batch.writer.PostgresUpsertItemWriterBuilder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.Map;

/**
 * Jobs for the lineage tests: {@code lineageJob} reads {@code SOURCE_ITEMS} with the kit's keyset
 * reader and upserts {@code CHUNKED_ITEMS} with the kit's upsert writer, so its datasets come from
 * the kit; {@code brokenLineageJob} fails.
 */
@Configuration(proxyBeanMethods = false)
public class LineageJobs {

    public static final String JOB = "lineageJob";
    public static final String BROKEN_JOB = "brokenLineageJob";

    @Bean
    @ConditionalOnMissingBean
    MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Bean
    Job lineageJob(JobRepository jobRepository, AdharSteps steps, DataSource dataSource) {
        return new JobBuilder(JOB, jobRepository).start(steps.<Long, Map<String, Object>>chunk("copyStep", 10)
                .reader(KeysetPagingItemReaderBuilder.<Long>of(dataSource, (row, index) -> row.getLong("ID"))
                        .name("sourceReader").select("ID").from("SOURCE_ITEMS").key("ID").build())
                .processor(id -> Map.of("ID", id, "WORKER", "lineage"))
                .writer(PostgresUpsertItemWriterBuilder.<Map<String, Object>>into(dataSource, "CHUNKED_ITEMS")
                        .columns("ID", "WORKER").conflictOn("ID").columnMapped().build())
                .build()).build();
    }

    @Bean
    Job brokenLineageJob(JobRepository jobRepository, PlatformTransactionManager transactionManager) {
        return new JobBuilder(BROKEN_JOB, jobRepository).start(new StepBuilder("breakStep", jobRepository)
                .tasklet((contribution, context) -> {
                    throw new IllegalStateException("the source table is gone");
                }, transactionManager).build()).build();
    }
}
