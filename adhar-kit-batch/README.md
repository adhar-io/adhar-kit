# Adhar Kit Batch

> Spring Batch 6 on the Adhar platform: one pod per run, a JDBC JobRepository with a managed
> schema, restarts that never duplicate, and exit codes the platform's Job policy understands.

Design: `adhar/docs/design/0025-batch-platform.md` (§5). The platform runs a batch job as a
`BatchJob` (a CronJob or a manual run, each one pod); this module is the code inside that pod.

## What it provides

| Area | Classes |
|---|---|
| Declaring a job | `@AdharBatchJob`, `@JobParam`, `ParamType`, `ParamSource`; `JobParameterSpec`(`Registry`) |
| The Kubernetes runner | `AdharBatchApplication`, `AdharBatchRunner`, `RunContext`, exit codes, termination summary |
| Restart safety | JDBC JobRepository in schema `batch` (Flyway), `ExecutionLease`, `RecoveryPolicy`, `GracefulStopLifecycle` |
| Steps | `AdharSteps` → `AdharChunkStepBuilder`; `FaultTolerance` (retry and skip presets, `deadLetter()`); `ControlTotals` |
| I/O | `KeysetPagingItemReaderBuilder`, `PostgresUpsertItemWriterBuilder`, `JsonLines{Reader,Writer}Builder`, `S3ItemReaderBuilder`, `S3ItemWriterBuilder`, plus the CSV/JSON/JDBC/JPA builders |
| Partitioning (one pod) | `LocalPartitioning`, `SqlKeyRangePartitioner`, `ObjectPrefixPartitioner` |
| Remote partitioning (a manager and workers) | `RemotePartitioning`, `@ConditionalOnBatchRole`, `PartitionWorker`, `JdbcPartitionTransport`, `StaleRequestGuard`, `WorkerStopHandler`, `PartitionPlanSplitter`, `WorkerLivenessWatch` |
| Telemetry | `BatchProgressMetrics`, `BatchMdc`, `ItemObservationTracingFilter` |
| Events | `BatchRunEvent` (`Started`, `Completed`, `Failed`, `Stopped`, `Skipped`, `Recovered`) |
| Operations | `BatchOperator` (`start`, `restart`, `stop`, `abandon`, `recover`, `findExecutions`); the ops commands of a run pod (`ADHAR_BATCH_COMMAND`: `abandon`, `recover`, `stop`, `status`, `housekeeping`, `dlq-replay`) |
| Embedded mode | `BatchScheduler` + `SchedulerLock` (a service that also runs a small job; not the platform path) |

Everything is active only when the application defines at least one `Job` bean: a web service
on `adhar-kit-starter` gets none of it (the starter carries this module as optional).

## Installation

```xml
<dependency>
    <groupId>com.adhar.kit</groupId>
    <artifactId>adhar-kit-batch</artifactId>
    <version>0.1.0</version>
</dependency>
<dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
    <scope>runtime</scope>
</dependency>
```

Optional, when used: `io.awspring.cloud:spring-cloud-aws-starter-s3` (S3/RustFS I/O),
`io.micrometer:micrometer-tracing` (the trace filter), `io.micrometer:micrometer-registry-otlp` and
`org.springframework.boot:spring-boot-opentelemetry` (OTLP metrics push, see adhar-kit-metrics),
`org.springframework.batch:spring-batch-integration` + `org.springframework.integration:spring-integration-amqp`
(remote chunking), `io.openlineage:openlineage-java` (lineage events).
Tests: `com.adhar.kit:adhar-kit-test-commons`, `org.springframework.batch:spring-batch-test`,
`org.testcontainers:testcontainers-postgresql`.

## A job

```java
@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        AdharBatchApplication.run(Application.class, args);   // exits with the run's code
    }
}

@Configuration
class ImportJobConfiguration {

    @Bean
    @AdharBatchJob(description = "Imports inbound records", parameters = {
        @JobParam(name = "businessDate", type = ParamType.DATE, source = ParamSource.SCHEDULE),
        @JobParam(name = "source", defaultValue = "inbound/records.csv", pattern = "^[a-zA-Z0-9/._-]+$"),
        @JobParam(name = "dryRun", type = ParamType.BOOLEAN, identifying = false, defaultValue = "false")})
    Job importJob(JobRepository jobRepository, Step importStep) {
        return new JobBuilder("importJob", jobRepository).start(importStep).build();   // no incrementer
    }

    @Bean
    Step importStep(AdharSteps steps, ItemReader<InputRecord> reader, RecordProcessor processor,
                    ItemWriter<Record> writer) {
        return steps.<InputRecord, Record>chunk("importStep")       // size: adhar.batch.chunk.size
            .reader(reader).processor(processor).writer(writer)
            .faultTolerance(FaultTolerance.transientInfrastructure()
                .skip(ValidationException.class, 100)
                .deadLetter())                                       // batch.ADHAR_BATCH_DEAD_LETTER
            .controlTotals(ControlTotals.balanced()                  // every record read is accounted for
                .expectRead(step -> step.getExecutionContext().getLong("trailer.records")))
            .build();
    }

    @Bean
    @StepScope
    JdbcPagingItemReader<InputRecord> reader(DataSource dataSource,
                                             @Value("#{jobParameters['businessDate']}") LocalDate day) {
        return KeysetPagingItemReaderBuilder.of(dataSource, InputRecord.class)
            .from("public.inbound_records").where("business_date = :day").parameter("day", day)
            .key("record_key").build();          // the key must be unique and NOT NULL: it is checked
    }

    @Bean
    JdbcBatchItemWriter<Record> writer(DataSource dataSource) {
        return PostgresUpsertItemWriterBuilder.<Record>into(dataSource, "public.records")
            .columns("record_key", "amount", "business_date").conflictOn("record_key").build();
    }
}
```

- **Identity.** The identifying parameters are the declared ones with `identifying = true`. A
  scheduled run's `businessDate` is the CronJob's scheduled time in the job's time zone, never
  `now()`. Business jobs have no incrementer (`allowIncrementer = true` is for housekeeping only).
- **No secrets in parameters.** They are stored in clear text; names such as `password`,
  `token` or `apiKey` are refused, and `sensitive = true` values are masked everywhere.
- **Exactly once.** Business writes and the JobRepository's progress share one transaction, so a
  restart resumes after the last commit. Keyset readers and upsert writers keep the boundary
  stable; the S3 writer writes one object per committed chunk with reusable keys.

## The Kubernetes runner

`adhar.batch.mode=auto` becomes `kubernetes` when `ADHAR_BATCH_JOB` is set, which the platform
always does. The runner then forces `spring.batch.job.enabled=false`,
`spring.main.web-application-type=none`, `spring.main.cloud-platform=none` and the shutdown phase
timeout, starts the named job once and exits.

| Input | From |
|---|---|
| `ADHAR_BATCH_JOB`, `_NAME`, `_ROLE`, `_TRIGGER`, `_PARAMS` (a JSON object), `_TIME_ZONE` | the composition or the client |
| `ADHAR_BATCH_K8S_JOB`, `ADHAR_BATCH_ACTOR`, `POD_NAME`, `POD_UID`, `POD_NAMESPACE`, `NODE_NAME` | the downward API |
| Scheduled time, attempt, image digest | one `GET` of the owner Job and of the pod (ServiceAccount token) |

| Exit | Meaning |
|---|---|
| 0 | Completed, or skipped: already complete, a duplicate run still alive, not a business day (`calendar`) |
| 1 | The JVM or context failed before the run (retried) |
| 2 | Invalid request: parameters, unknown job, incrementer, in-memory repository, migration, business date, unsupported, a chunked pod that cannot reach its queues (`chunking-connection`), a role, distribution or partition setting that does not bind, a missing or invalid calendar (`calendar-file`), a restart of a job that lost a step (`definition-changed`) (not retried) |
| 3 | Failed, not retryable: `NonRetryableBatchException`, skip limit exceeded, control totals (`control-totals`) (not retried) |
| 4 | Stopped on request |
| 5 | Failed, retryable |
| 6 | Abandoned: a new identity is needed |
| 7 | Repository state unknown |
| 143 / 137 | SIGTERM (STOPPED is recorded first) / OOM |

On exit the runner writes a summary (`{"v":1,"job":…,"status":…,"exitCode":…,"outcome":…,
"read":…,"written":…,"skipped":…,"deadLettered":…,"steps":[…]}`, at most 3,584 bytes) to
`/dev/termination-log` and stdout, which the Console and the CLI show. A run that finds its
instance still STARTED checks the owner pod and the execution lease: it recovers a dead owner's
execution, waits for a terminating one, and skips (exit 0) while the owner is alive.

After a COMPLETED run the runner also does the JobRepository's housekeeping (design 0025 D4) when
`adhar.batch.retention.days` is set (the platform passes `ADHAR_BATCH_RETENTION_DAYS` and
`_KEEP_LAST`): it deletes the job's instances whose last activity is older than `days`, keeping
the newest `keep-last`, always the newest FAILED or STOPPED one of a restartable job (the next
restart resumes it), and any instance still running. Dead letters stay. A housekeeping that fails
is logged and counted (`adhar.batch.housekeeping{result=failed}`) and never changes the run's exit
code.

### Calendars, control totals and the restart guard

**Business calendar (D5).** With a calendar the platform mounts it and sets
`ADHAR_BATCH_CALENDAR` (`adhar.batch.calendar`) to its path, a `calendar.yaml` read by the same
`BusinessCalendarParser` the Quartz engine uses. A run triggered by the `schedule`, a `dependency`
or a `backfill` whose business date is not a business day starts nothing and exits 0, `skipped`
with reason `calendar`; a person's run (`manual`, `restart`, `smoke`, ...) is never skipped and
does not read the file. A calendar that is missing or invalid exits 2 `calendar-file`, and a
calendar run with no business date at all exits 2 `business-date` rather than judge today. The
business date is judged as the date it is: the calendar's `timeZone` matters to the Quartz engine,
which turns instants into dates.

**Control totals.** `AdharChunkStepBuilder.controlTotals(ControlTotals)` checks the counts the
summary reports when the step ends: `balanced()` (every item read is written, filtered or skipped
in processing or writing) and `expect(Count, step -> n)` / `expectRead` / `expectWritten` for counts
the job knows, such as a trailer's record count. The totals are the whole identity's: what each
chunk commit counted is carried in the step's ExecutionContext, so a restart is checked on
everything its instance did, and a rolled-back chunk is never counted. A mismatch fails the step
with `ControlTotalsException`: exit 3, outcome `failed`, reason `control-totals`, the mismatch in
`exitDescription`. On a partitioned step each partition is checked on its own totals, and a
remote partition's mismatch reaches its manager through the partition's recorded exit description,
so the run still exits 3 `control-totals`. It also catches what Spring Batch 6 alone does not: a non-skippable write
failure during a chunk's item-by-item scan leaves the reader's saved position past the whole
chunk, so the restart never reads the chunk's remaining items and completes without them.

**Version-safe restart.** Before a FAILED or STOPPED execution is restarted (or a dead owner's is
recovered), every step the identity's executions ran must still be a step of the job, nested flows
and partition workers included: a partition execution (`<worker>:<partition>`) is judged by its
worker step, because a restart finds each partition by that name and a renamed worker would run
every partition again, the completed ones too. A new image that renamed or
removed one would otherwise resume into the wrong steps: Spring Batch restarts by step name, so the
renamed step starts from scratch and the removed one is never finished. The runner then exits 2
`definition-changed`, naming the missing steps and both image digests, and changes nothing.
Restart on the image that ran it, abandon the execution and run a new identity, or set
`adhar.batch.restart.definition-check=warn` to log and restart anyway. A job whose steps cannot all
be listed (a custom `Job`, a flow step or partitioned step that cannot be read) is not checked.

### Ops commands

With `ADHAR_BATCH_COMMAND` set the runner carries out THAT on `ADHAR_BATCH_EXECUTION_ID` instead
of the job, resolving no parameters: this is how `adhar batch abandon|recover|dlq --replay` and the
Console act on the job's own repository with the job's own credentials. Only the single or manager
pod acts; a worker exits 0 (`skipped`, reason `worker`).

| Command | Does | Exit and reason |
|---|---|---|
| `abandon` | an ended execution (or one a dead owner left running, recovered first) becomes ABANDONED; its identity then exits 6 | 0 `abandoned` \| `already-abandoned` |
| `recover` | an execution a dead owner left STARTED becomes FAILED, so its identity can run or restart | 0 `recovered` \| `nothing-to-recover` |
| `stop` | asks a running execution to stop at its next chunk boundary; waits `shutdown.timeout` for its owner to let go | 0 `stopped` \| `stop-requested` \| `not-running` |
| `status` | reports the execution (default: the job's latest), changing nothing | 0, the status in lower case |
| `housekeeping` | the retention above, on demand | 0 `housekept`; 5 `housekeeping` when it fails |
| `dlq-replay` | sends ONLY that execution's unreplayed dead letters through their step's processor and writer again, each in its own transaction that marks it `REPLAYED_AT`; an item a restart dead-lettered again is written once (below) | 0 `replayed` \| `nothing-to-replay`; **3 `rejected`** while any remain |

An execution whose owner pod may still hold it is refused (exit 2 `owner-alive`; a terminating
owner is waited for, as a run waits). That includes an execution the repository already says is
STOPPED while its lease is held: Spring Batch 6 records a `stop` at once, steps included, while
the owner is still on its way to the next chunk boundary, so the lease, not the status, says when
it has let go. A run of that identity is a duplicate (exit 0) until then, never a second writer;
once the owner is gone, `recover` releases the lease it left (`recovered`, the execution stays
STOPPED and restarts). Other refusals exit 2 with `unknown-command`,
`execution-id`, `unknown-execution`, `other-job`, `completed`, `running` or `retention`. A
dlq-replay that leaves items rejected exits 3 because a succeeded ops Job is reused by its name and
never runs again. Items stay rejected when they fail again, were skipped in `read` (no item), or
belong to a step whose writer is an `ItemStream`, was set through `customize(...)`, or whose name
two steps share. Step-scoped processors and writers see the original execution's parameters. Every
ops run's summary carries `command`, the execution's `executionId` and `status` (absent, as D13
says, when no such execution exists), a `reason`, and what it counted
(`replayed`/`rejected`/`duplicates`, `deleted`/`kept`, `runningSteps`), never item counts.

**One write per item across a restart.** A write-phase dead letter commits on its own while
Spring Batch scans the failed chunk item by item, so a step that fails before that chunk commits
keeps it, and the restart reads the chunk again and dead-letters the same item a second time,
under the new execution. The replay therefore treats a dead letter of ANOTHER execution of the
same JobInstance, with the same step name and the same item (its type and its JSON value,
compared by SHA-256), as a twin: replaying one claims the first unreplayed twin of every other execution in
the same transaction, marks it replayed with `REPLAY_EXECUTION_ID` set to the replaying execution
and counts it in `duplicates` instead of writing it. A dead letter whose twin was already written
(recorded after that replay) is only marked, and an item that fails again rolls its twins' claims
back with its own. Never twins: rows of different steps or instances, different items that share a
key, and two equal rows of ONE execution (its input held the item twice; each is written). The
same JSON value is the same item: member order and whitespace do not count (a release that
reorders an item's fields between the failed run and its restart, or an application's own table
that keeps `ITEM` as text rather than JSONB), every digit of a decimal, an array's order and the
type do. Once housekeeping has deleted the execution its instance is unknown and nothing is
deduplicated.
`REPLAY_EXECUTION_ID` names the execution whose replay wrote the item. No schema change.

## Partitioning inside one pod

```java
@Bean
Step importManager(JobRepository jobRepository, DataSource dataSource, Step importStep) {
    return LocalPartitioning.of(8, 4).step("importManager", jobRepository,
        SqlKeyRangePartitioner.of(dataSource, "public.inbound_records", "id").build(), importStep);
}
```

The worker's reader is `@StepScope` and reads `#{stepExecutionContext['minKey']}` /
`['maxKey']`. A restart re-runs only the partitions that did not complete, each from its last
commit, over the ranges recorded by the first attempt. The partitioner runs once per identity: its
output is the **plan** (`adhar.partition.plan` in the manager step's context, saved before any
partition is), and every restart is split from it (`PartitionPlanSplitter`). A manager killed while
it recorded the partitions (Spring Batch saves each one empty first, then its range) therefore
cannot leave a partition that restarts with no range and reads nothing: a partition the plan names
but no attempt recorded, or whose last record is empty, starts from its last written record or
its planned range. `ObjectPrefixPartitioner` makes one
partition per S3 prefix (`#{stepExecutionContext['prefix']}`).

## Remote partitioning (a manager and workers)

A `BatchJob` with `mode: partitioned` runs one manager pod and `workers` worker pods: a Volcano
gang (`ADHAR_BATCH_ROLE=manager|worker`) or, without Volcano, one Indexed Job whose index 0 is the
manager (`ADHAR_BATCH_ROLE=indexed`, `JOB_COMPLETION_INDEX`). One image, one configuration:

```java
@Bean
@AdharBatchJob(parameters = @JobParam(name = "businessDate", type = ParamType.DATE, source = ParamSource.SCHEDULE))
Job importJob(JobRepository jobRepository, RemotePartitioning partitioning, DataSource dataSource) {
    return new JobBuilder("importJob", jobRepository).start(partitioning.manager("importManager", "importStep",
        SqlKeyRangePartitioner.of(dataSource, "public.inbound_records", "id").build())).build();
}

@Bean
@ConditionalOnBatchRole(BatchRole.WORKER)          // never built in the manager
Step importStep(AdharSteps steps, JdbcPagingItemReader<Record> rangeReader, ItemWriter<Record> writer) {
    return steps.<Record, Record>chunk("importStep").reader(rangeReader).writer(writer).build();
}
```

It needs `org.springframework.batch:spring-batch-integration` and
`org.springframework.integration:spring-integration-jdbc` (optional dependencies of the kit; a
worker without them exits 2, `unsupported`). The job exists in every role: a worker computes the
run's identity from its declared parameters exactly as the manager does.

- **The manager** (Spring Batch Integration's `RemotePartitioningManagerStepBuilder`, polling the
  JobRepository) splits the input into `adhar.batch.partition.grid-size` partitions and writes one
  request per partition to the **partition channel**: `batch.INT_CHANNEL_MESSAGE` (migration
  `V6_0_2`), a queue in the application's own database, one message group per run identity
  (`adhar-batch:<job>:<jobKey>`). It gives up after `adhar.batch.partition.timeout`.
- **Workers** are interchangeable: each claims a request (a single `DELETE … RETURNING`, so one
  worker per request), runs the partition and takes the next, until the identity's execution
  COMPLETED (exit 0). A FAILED or STOPPED execution does not end a worker: a restart is coming.
- **Restarts re-run only unfinished partitions**, each from its last commit, over the plan the
  first attempt recorded (see local partitioning above).
- **A worker killed mid-partition** (SIGKILL, OOM) does not hold the run until the timeout.
  Workers hold no lease; each records itself as its partition's owner (`PartitionOwner`: pod
  name, uid, step execution) before running it, and in a cluster the manager's
  `WorkerLivenessWatch` reads those pods every three poll intervals. A running partition whose
  owner pod is gone (404), replaced (another uid under its name) or ended is marked FAILED: the
  other partitions finish, the manager step fails retryable (exit 5) and the Job's retry runs
  that partition from its last commit. A terminating pod is left to stop its own partition. On
  Volcano the gang's `PodFailed → RestartJob` usually comes first.
- **Stale requests** never run: the manager clears the run's group before it sends, and a worker
  discards a request whose execution is not STARTED or not the latest, or whose partition already
  started.
- **Fencing (INV-4).** A worker that is slow rather than dead cannot write into a partition that is
  running again: `recover`, and a manager that stops waiting, mark the old partition FAILED, so the
  slow worker's next chunk commit fails on its version and its writes roll back with it.
- **SIGTERM on a worker** stops only its own partition at the next chunk boundary. The manager
  fails the run as retryable (exit 5) rather than STOPPED (exit 4, an operator's stop), so the Job
  retries it and the restart re-runs that partition. A partition that failed with a
  `NonRetryableBatchException` or a skip limit fails the run with exit 3.
- **Scheduled gangs.** On Volcano, `ADHAR_BATCH_K8S_JOB` is the pod's `volcano.sh/job-name`. A
  name `batch/v1` does not know is read as a Volcano Job (`batch.volcano.sh/v1alpha1`, the composed
  Role grants `get` on it): the business date comes from the Volcano CronJob's
  `volcano.sh/cronjob-scheduled-timestamp`, the attempt from the gang's `status.retryCount`.
- **Role `single`** (a local run, a test, a service) plays every part: `manager(…)` runs the same
  partitions in the one process.

The transports `kafka` and `amqp` are reserved names: a partitioned run that names one exits 2
(`unsupported`).

## Remote chunking (a manager reads, workers process and write)

A `BatchJob` with `mode: chunked` runs one manager pod and worker pods. The manager reads, and
sends each chunk as a message to the run's request queue; the workers process and write it in
their own transaction and answer on the reply queue. Use it when a job is bound by processing or
writing rather than reading, and cannot be split by key (otherwise partition it: it scales further
and restarts more precisely). It needs `spring-batch-integration` and `spring-integration-amqp`.

```java
@Bean
@AdharBatchJob(parameters = @JobParam(name = "businessDate", type = ParamType.DATE, source = ParamSource.SCHEDULE))
Job scoreJob(JobRepository jobRepository, RemoteChunking chunking, ItemReader<Account> reader,
             ItemProcessor<Account, Score> scorer, ItemWriter<Score> upsert) {
    return new JobBuilder("scoreJob", jobRepository).start(chunking.<Account, Score>step("scoreStep")
            .reader(reader).processor(scorer).writer(upsert).build()).build();
}
```

Define the job the same way for every role. What `build()` returns depends on the pod:

- **`chunked`, role `manager`** (or `indexed` at `JOB_COMPLETION_INDEX` 0): a chunk step that reads
  and publishes each chunk. It holds at most `adhar.batch.chunking.throttle-limit` chunks in flight,
  and the step fails when no reply arrives within `adhar.batch.chunking.timeout`. The step's write
  count is the workers' count.
- **`chunked`, role `worker`** (or `indexed` at any other index): the worker serves the step's
  processor and writer until the run's execution completes. It never starts the job.
- **Anything else** (role `single`, a local run, a test, the local profile, `mode: partitioned`):
  Batch 6 **local chunking**. The step reads, and `adhar.batch.chunking.local-threads` threads (one
  per CPU by default) process and write the chunks.

The connection comes from the environment the platform mounts, and from nothing else:

| Variable | From |
|---|---|
| `ADHAR_BATCH_CHUNKING_REQUESTS_<key>`, `ADHAR_BATCH_CHUNKING_REPLIES_<key>` | the request and reply `Queue` Secrets (`envFrom`). Keys keep their case: `host`, `port`, `vhost`, `queue`, `deadLetterQueue`, `username`; optionally `exchange`, `routingKey`. `passwordSecret`/`passwordKey` are pointers and are never read |
| `ADHAR_BATCH_CHUNKING_PASSWORD` | the broker password |
| `ADHAR_BATCH_CHUNKING_TIMEOUT` | `adhar.batch.chunking.timeout` (`<n>s`) |

Both queues must be on one broker: one connection is built from the request keys. A chunk is
published, persistent and with publisher confirms, to the default exchange with the queue's name as
the routing key, or to `exchange` with `routingKey` when the Queue is bound to one. An unroutable
chunk fails the manager's step rather than being lost. The kit never declares a queue; the
platform's `Queue` XRs do. `deadLetterQueue` is required, so a Queue with `deadLetter.enabled: false`
cannot carry a chunked run.

**Failing closed.** A pod of a chunked run exits 2 before parameters are resolved or a step runs,
and no pod runs the job as a single run, when:

- a connection variable is missing or not a number, the reply queue is the request queue, or the
  two queues name different brokers (`chunking-connection`; every problem is named, the password
  never is);
- the role is `single` (`unsupported`);
- the job has no `RemoteChunking` step (`unsupported`);
- the dependencies are missing (`unsupported`, naming them).

A pod carrying `ADHAR_BATCH_DISTRIBUTION` is a run pod (`kubernetes` mode) whatever
`ADHAR_BATCH_MODE` says. Only the platform's run template sets that variable, and `embedded` there
would hand the pod to Spring Boot's job runner. The ops commands (`ADHAR_BATCH_COMMAND`) work on a
chunked template.

**Delivery guarantees.**

- **Ack after commit.** A worker consumes one chunk at a time on a transacted channel. It processes
  and writes the chunk in a database transaction. Its reply, any dead-letter copy and the
  acknowledgement then commit together in one broker transaction, after the database commit. A
  worker that dies before that point leaves the chunk unacknowledged, and the broker gives it to
  another worker. A worker that dies after the database commit has written the chunk once already,
  so **writers must be idempotent** (an upsert such as `PostgresUpsertItemWriterBuilder`, or staged
  S3 parts).
- **Poison chunks.** A chunk that fails is requeued once. If it fails again it goes to the
  dead-letter queue with the header `x-adhar-batch-dead-letter-reason`, the manager is told, and the
  step fails. A message that cannot be read, or that names a class outside the trusted packages,
  goes straight to the dead-letter queue. So does a chunk the broker has delivered 5 times
  (`x-delivery-count`, quorum queues only).
- **Stale replies.** The manager counts only replies to the step execution running in its own pod,
  and each chunk once. A reply from an earlier execution of the same job instance, a duplicate or
  an unreadable reply is discarded and logged.
- **Restarts** follow Spring Batch. The restarted manager reads on from the reader state the failed
  execution committed. It does not wait for the failed execution's outstanding replies; those
  replies are stale.

Items are Java-serialized: they must be `Serializable`, and their classes must be in `java.*`,
`org.springframework.batch.*`, `com.adhar.kit.batch.*`, the application's own packages or
`adhar.batch.chunking.trusted-packages`. The processor and writer must be thread-safe. On a
worker, the writer's `ItemStream` callbacks are not called: there is no step execution there.

Two limitations:

- On a classic queue (the platform's default), a chunk that kills the worker's JVM outright is
  redelivered without limit. Classic queues keep no delivery count, so use a quorum queue for jobs
  that can crash this way.
- Chunked steps of one job run one after another, never in a split.

## Lineage (OpenLineage)

With `OPENLINEAGE_URL` set and `io.openlineage:openlineage-java` on the class path, every job
execution sends OpenLineage run events through the client's HTTP transport. It sends `START`, then
`COMPLETE`, `FAIL` (with the error) or `ABORT` (stopped or abandoned). The platform's
`lineage.enabled` sets these variables:

| Variable | Meaning |
|---|---|
| `OPENLINEAGE_URL` | The receiver; lineage is on when it is set |
| `OPENLINEAGE_ENDPOINT` | The path under it (the client's default `/api/v1/lineage` when unset). A URL with a path keeps it |
| `OPENLINEAGE_NAMESPACE` | The job's namespace (`default` when unset) |
| `OPENLINEAGE_API_KEY` | Sent as `Authorization: Bearer <key>` |

The job is named `<ADHAR_BATCH_NAME>.<job>` (`spring.application.name` stands in outside the
platform). The START event and the end event share one run id per execution. Inputs and outputs
come from the kit's own readers and writers:

- `KeysetPagingItemReaderBuilder` over a table, and `PostgresUpsertItemWriterBuilder`, give
  `postgresql://<host>:<port>/<db>.<schema>.<table>`.
- `S3ItemReaderBuilder` and `S3ItemWriterBuilder` give `s3://<bucket>/<prefix>`.

A reader or writer given only SQL (`JdbcItemReaderBuilder`, `JdbcItemWriterBuilder`, a keyset
reader over a join) has no dataset.

Lineage is advisory. The run's thread only puts an event on a bounded queue
(`adhar.batch.lineage.queue-capacity`; when it is full, the oldest event is dropped). One daemon
thread POSTs the events, each with `adhar.batch.lineage.request-timeout`. A receiver that is down,
slow or answers 401 is logged and counted, and never changes the exit code. When the application
stops, the queue gets `adhar.batch.lineage.flush-timeout` to drain and no more. Whatever is left is
abandoned and counted. Every event is counted once in `adhar.batch.lineage.events{result}`, with
`result` one of `sent`, `failed`, `dropped` or `unsent`. With the URL set but the client missing,
one WARN says so and no event is sent.

## S3 and RustFS

Configure Spring Cloud AWS path-style (`spring.cloud.aws.s3.endpoint`,
`spring.cloud.aws.s3.path-style-access-enabled=true`) and pass its `S3Client`:

```java
S3ItemReaderBuilder.<InputRecord>of(s3Client, "inbound").prefix("day=" + day + "/").suffix(".jsonl")
    .jsonLines(InputRecord.class).build();
S3ItemWriterBuilder.<Record>of(s3Client, "outbound").prefix("records/day=" + day + "/").build();
```

A prefix is listed completely (the SDK paginator; `S3Template.listObjects` stops at 1,000 keys),
and a restart over input that changed since the failed attempt is refused.

## Telemetry

- Spring Batch's own meters (`spring.batch.*`), plus `adhar.batch.run`, `adhar.batch.last.commit`
  and `adhar.batch.items.dead.lettered`. A run pod pushes them over OTLP when the
  `OTEL_EXPORTER_OTLP_*` variables are set (adhar-kit-metrics), and once more on exit.
- Traces have job, step and chunk spans only; per-item observations stay metrics
  (`adhar.batch.telemetry.trace-items=true` traces them).
- Every log line of a run carries `batch.job`, `batch.instance`, `batch.execution`, `batch.step`,
  `batch.partition`, `batch.businessDate` and `k8s.job` in the MDC; an in-service run on Quartz
  also `batch.run` (its name, naming v1) and `batch.trigger` (the trigger's key).
- In-service schedules add `adhar.batch.scheduler.*` meters on both engines (see
  [In-service scheduling on Quartz](#in-service-scheduling-on-quartz)).

## Testing

```java
@AdharBatchTest                                  // real auto-configuration on PostgreSQL 18.4
class RestartIT {
    @Autowired JobOperatorTestUtils jobs;
    @Autowired FailureInjector failures;         // a bean of the test configuration
    @Autowired JdbcTemplate jdbc;

    @Test
    void aRestartWritesEachRecordOnce() throws Exception {
        RestartScenario.of(jobs).withParameters(params).failingAt(failures, 150L).run()
            .assertStepHistory("importStep", BatchStatus.FAILED, BatchStatus.COMPLETED)
            .assertResumedFromLastCommit("importStep", 1_000)
            .assertExactlyOnce(jdbc, "records", "record_key", 1_000);
    }
}
```

`BatchContractAssertions.assertContract(context, Path.of("deploy/base/batchjob.yaml"))` fails the
build when the `BatchJob` manifest's parameters differ from `@AdharBatchJob`, its memory is below
1Gi, or its grace period does not exceed `adhar.batch.shutdown.timeout`.

## Properties

| Property | Default | Meaning |
|---|---|---|
| `adhar.batch.enabled` | `true` | Module switch; at least one `Job` bean is also required |
| `adhar.batch.mode` | `auto` | `auto` \| `kubernetes` \| `embedded` |
| `adhar.batch.job` | env `ADHAR_BATCH_JOB` | The job a Kubernetes run executes |
| `adhar.batch.role` | env `ADHAR_BATCH_ROLE` (`single`) | `single` \| `manager` \| `worker` \| `indexed` |
| `adhar.batch.repository.schema` / `.table-prefix` | `batch` / `BATCH_` | The JobRepository's schema-qualified prefix |
| `adhar.batch.repository.migrate` | `true` | Run the kit's Flyway migrations of that schema |
| `adhar.batch.repository.allow-in-memory` | `false` | Tests only; a Kubernetes run refuses an in-memory repository |
| `adhar.batch.recovery.heartbeat-interval` / `.stale-after` / `.max-wait` | `30s` / `2m` / `10m` | Execution lease |
| `adhar.batch.shutdown.timeout` | `90s` | Graceful stop; must be below the pod's grace period |
| `adhar.batch.exit.already-complete` | `success` | `success` (exit 0) \| `fail` (exit 3) |
| `adhar.batch.calendar` | env `ADHAR_BATCH_CALENDAR` (none: every day is a business day) | D5: the calendar a `schedule`, `dependency` or `backfill` run is skipped by |
| `adhar.batch.restart.definition-check` | `refuse` | `refuse` (exit 2 `definition-changed`) \| `warn`: a restart of a job that no longer has a step its identity ran |
| `adhar.batch.chunk.size` / `adhar.batch.page.size` | `100` / `500` | Builder defaults |
| `adhar.batch.retry.max-attempts` / `.initial-backoff` / `.max-backoff` | `3` / `1s` / `30s` | Retry presets |
| `adhar.batch.dead-letter.enabled` | `true` | JDBC dead-letter table (and the `dlq-replay` ops command) |
| `adhar.batch.retention.days` / `.keep-last` | env `ADHAR_BATCH_RETENTION_DAYS` (none: no housekeeping) / `_KEEP_LAST` (30) | D4 housekeeping after every COMPLETED run and on the ops command `housekeeping` |
| `adhar.batch.telemetry.trace-items` | `false` | Per-item spans |
| `adhar.batch.partition.transport` | env `ADHAR_BATCH_PARTITION_TRANSPORT` (`jdbc`) | `jdbc`; `kafka` and `amqp` are reserved |
| `adhar.batch.partition.grid-size` | env `ADHAR_BATCH_PARTITION_GRIDSIZE` (4) | Partitions per run; the platform passes 4 × workers |
| `adhar.batch.partition.poll-interval` | `5s` | How often the manager and idle workers read the repository |
| `adhar.batch.partition.timeout` | env `ADHAR_BATCH_PARTITION_TIMEOUT` (none) | How long the manager waits for every partition; the platform passes the deadline less 5 minutes |
| `adhar.batch.distribution` | env `ADHAR_BATCH_DISTRIBUTION` (`partitioned`) | `partitioned` \| `chunked` (remote chunking). Set, the variable also makes `adhar.batch.mode` ignored |
| `adhar.batch.chunking.timeout` | env `ADHAR_BATCH_CHUNKING_TIMEOUT` (none: until the pod's deadline) | How long the manager waits for outstanding chunk replies |
| `adhar.batch.chunking.throttle-limit` / `.poll-interval` | `6` / `5s` | Chunks in flight per manager; how often an idle worker looks for the end of the run |
| `adhar.batch.chunking.local-threads` | one per CPU | Threads of local chunking (role `single`, the local profile) |
| `adhar.batch.chunking.trusted-packages` | — | Packages chunk items may come from, besides `java`, Spring Batch, the kit and the application's own |
| `adhar.batch.lineage.flush-timeout` / `.request-timeout` / `.queue-capacity` | `5s` / `5s` / `64` | Lineage: the most stopping waits for unsent events; one POST; events waiting |
| `adhar.batch.scheduler.enabled` / `.time-zone` / `.misfire-threshold` / `.lock` | `false` / `UTC` / `10m` / `jdbc` | Embedded mode |
| `adhar.batch.scheduler.lock-lease` / `.lock-renew-interval` / `.pool-size` / `.jobs.<job>` | `2m` / `30s` / `2` / — | Embedded mode |
| `adhar.batch.scheduler.engine` | `simple` | `simple` \| `quartz` (needs `spring-boot-starter-quartz`) |
| `adhar.batch.quartz.scheduler-name` | `${spring.application.name}` | The Quartz cluster's identity: one per service. `spring.application.name` itself is required with the engine `quartz` |
| `adhar.batch.quartz.cluster-checkin-interval` / `.misfire` / `.max-catch-up` | `15s` / `latest` / `24` | Failover speed; default misfire policy (`skip` \| `latest` \| `all`); most slots `all` runs |
| `adhar.batch.quartz.jobs.<job>.name` | the bean name as a DNS label | The schedule name, naming v1's `<batchjob>` |
| `adhar.batch.quartz.triggers.<job>[n].*` | — | `name`, `kind` (`cron` \| `interval` \| `daily`), `expression` \| `every`/`start` \| `from`/`to`/`every`/`days`, `time-zone`, `calendar`, `misfire`, `priority`, `parameters` |
| `adhar.batch.quartz.calendars.<name>.*` | — | `file` (a D5 `calendar.yaml`), or `time-zone`, `weekend-days`, `holidays`, `business-days` |
| `adhar.batch.quartz.calendars.refresh-interval` | `5m` | Re-read of calendar files |
| `adhar.batch.quartz.report.enabled` / `.name` / `.min-interval` | in Kubernetes / `<scheduler-name>-batch-schedules` / `10s` | The schedule report |

Renamed directly, with no aliases: `table-prefix` → `repository.table-prefix`,
`default-chunk-size` → `chunk.size`, `default-page-size` → `page.size`, `max-retries` →
`retry.max-attempts`. Removed with the asynchronous launcher: its concurrency limit, and
`retry-on-failure`. `RetryableStepBuilder` was replaced by `AdharSteps` and `FaultTolerance`, and
`metrics.BatchMetrics` is `telemetry.BatchProgressMetrics`.

## Embedded mode

A service that also runs a small job can schedule it in-process:
`adhar.batch.scheduler.enabled=true` and `adhar.batch.scheduler.jobs.nightlyReport: "0 0 2 * * *"`.
The launch is synchronous, a JDBC lock (renewed while the run lasts) keeps it to one replica, and
the nominal fire time is the run's identity, so a double fire is the same JobInstance.
`BatchFacade.getInstance()` (or `adhar.getBatch()`) exposes `scheduleJob`, `cancelJob`,
`listScheduledJobs`, `getJobStats` and the `BatchOperator`. It is not the platform path: a long or
heavy job belongs in a `BatchJob`.

## In-service scheduling on Quartz

`adhar.batch.scheduler.engine=quartz` (and `spring-boot-starter-quartz` on the classpath) puts the
same `BatchScheduler` on a clustered Quartz JDBC store in the batch schema (`batch.QRTZ_*`, the
kit's second Flyway stream). Every replica of the service shares it: a slot runs once across them,
a replica that dies mid-run is re-fired on another and the run resumes from its last commit, and
each trigger has a misfire policy. Both engines name a slot's run alike (`SlotIdentity`, naming v1),
so a service switches engine without losing a JobInstance.

```yaml
adhar.batch:
  scheduler: { enabled: true, engine: quartz, time-zone: Asia/Singapore }
  quartz:
    calendars:
      sg-business: { file: /etc/adhar/batch/calendar/calendar.yaml }   # D5's calendar.yaml
    triggers:
      importJob:
        - { name: nightly, kind: cron, expression: "0 30 1 ? * *", calendar: sg-business }
        - { name: office, kind: daily, from: "09:00", to: "17:00", every: 5m, days: [MONDAY, FRIDAY] }
        - { name: poll, kind: interval, every: 5m, misfire: skip }
```

- **Triggers.** `cron` (Quartz syntax), `interval` (on the grid `start + n × every`) and `daily`
  (a window on days of the week; it runs in the JVM's zone). The `adhar.batch.scheduler.jobs`
  Spring cron schedules still work: each is converted, and the two parsers' next 400 fire times,
  in UTC, three daylight-saving zones and the service's own `adhar.batch.scheduler.time-zone`,
  must agree or the start fails naming the slot. One kind of difference only WARNS (decided
  2026-11-22): a time a clock change repeats or skips, such as a nightly 01:30 in New York or
  London, where Spring fires at the earlier offset (and again at the later) and Quartz once at
  the later; or, around a change at 23:00 or of half an hour or two hours (Nuuk, Lord Howe,
  Troll), a fire one parser drops and the other keeps. A difference counts only when the zone
  changes offset there and the parsers agree at both offsets, so a wrong conversion still fails
  however close to a change it lands. The service starts; one WARN names each zone, the date
  and both fire times, says whether the service's own zone is affected, and gives the remedies
  (move it out of the hours those changes repeat or skip, 01:00-02:59 in New York, London and
  Sydney, or write it as a Quartz `cron` trigger); `adhar.batch.scheduler.cron.dst.differences`
  (job) counts one per zone.
- **Calendars.** D5's rule: a date is a business day when it is in `businessDays`, or is neither a
  `weekendDays` day nor in `holidays`. An excluded day never fires. A trigger and its calendar
  share one zone or the start fails; a calendar file is re-read every `refresh-interval`, and an
  invalid one, or one whose zone changed, keeps the previous version (counted) — at start it fails
  the start.
- **Runtime triggers.** `BatchTriggers` (a bean only on `quartz`) stores durable one-shot triggers
  keyed by the run's name, so the same identity twice is one trigger and one run:

  ```java
  Result result = triggers.fireNow("importJob", Map.of("file", "orders-0412.csv"));
  // result.status(): SCHEDULED (stored), PENDING (stored already, or running), COMPLETED (nothing stored)
  triggers.fireAt("reportJob", Instant.parse("2026-11-20T09:00:00Z"), Map.of());
  triggers.list();   triggers.cancel(result.runName());
  ```

  A `fireNow` identity is the caller's parameters only: a `@JobParam(source = SCHEDULE)` is passed
  explicitly, and a job whose identity would be empty is refused (use `fireAt`, keyed on the
  instant). Invalid parameters throw `ParameterValidationException` before anything is stored.
- **One service per scheduler name.** Each JobDetail records its application; a start that finds
  another application's jobs under its `scheduler-name` fails. A job the application stopped
  defining is removed with its triggers, so a rolling update's newest start wins. The application
  is `spring.application.name`, and the engine `quartz` refuses to start without it: were the
  scheduler's name used instead, two unnamed services sharing a `scheduler-name` and database
  would each take the other's jobs for its own retired ones and delete them. A service that already
  ran without a name recorded its `scheduler-name` as the owner: give it that as its
  `spring.application.name`, or its next start is refused as another application's.
- **Meters** (both engines): `adhar.batch.scheduler.next.fire` (gauge, epoch seconds; job,
  trigger), `adhar.batch.scheduler.fires` (job, trigger, outcome: `ran`, `skipped-complete`,
  `skipped-duplicate`, `misfire-skipped`, `recovered`, `failed-to-start`),
  `adhar.batch.scheduler.instances`, `adhar.batch.scheduler.report.failures`,
  `adhar.batch.scheduler.calendar.failures` and, on `quartz`, `adhar.batch.scheduler.cron.dst.differences`
  (job: zones in which a converted Spring cron fires elsewhere at a clock change). One INFO line per fire names the trigger, the slot,
  the run and the outcome; `BatchRunEvent.Skipped` (`already-complete`, `duplicate`, `misfire`) and
  `Recovered` carry the run's name (`getRunName()`).
- **The schedule report.** In Kubernetes the service writes `ConfigMap <scheduler-name>-batch-schedules`
  (the scheduler name lower-cased into a valid ConfigMap name)
  (key `schedules.json`, version 1, ≤ 256 KiB, `truncated` when cut), which the Console and
  `adhar batch schedules` read. Its ServiceAccount needs `create` on `configmaps` and
  `get`/`update`/`patch` on that name; without them every write is counted, never thrown.
