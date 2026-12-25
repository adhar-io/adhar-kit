# Changelog

All notable changes to the Adhar Kit project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- **adhar-kit-temporal** — a Temporal worker or client on the Adhar platform (design 0029 §10.2,
  T4-K1 and T5-K1; the version stays 0.1.0). Configures Temporal's own
  `temporal-spring-boot-starter` (temporal-bom 1.41.1, imported by `adhar-kit-bom`): the
  `DurableWorker` composition's `ADHAR_TEMPORAL_*` variables mapped onto `spring.temporal.*` at
  the lowest precedence, HTTPS always explicit (a bearer token alone never turns it on), the
  platform CA and server name and a Keycloak client-credentials token on every call through a
  `WorkflowServiceStubsPlugin`, a start refused when the connection would be unsafe (OIDC without
  TLS, TLS without a CA, a platform namespace), `AdharApplication`/`AdharEnvironment` search
  attributes on every start, workers that stop polling and drain on SIGTERM, a `temporal`
  readiness indicator, common tags on the SDK's meters and an opt-in Jackson 3 payload converter.
  `AdharDurableWorkflows.start` requests a `DurableRun` as the service's own ServiceAccount, with
  the actor read from a `SelfSubjectReview` and the definition's spec hash computed with the
  interpreter's canonical JSON. Usage in `adhar-kit-temporal/README.md`.
- **adhar-kit-test-commons** — Temporal test support (design 0029 T4-K2): `@AdharTemporalTest`
  (the whole worker on the starter's in-process test server, the platform's TLS and Keycloak
  settings switched off below the test's own properties) and `HistoryReplayer` (every recorded
  history in a classpath directory replayed against the current workflow code, every failure
  named, an empty directory refused; `record` writes one). `temporal-testing` and
  `adhar-kit-temporal` are `provided` and optional, so nothing Temporal reaches a project that
  does not use it.
- **adhar-kit-batch** — Spring Batch 6 as the platform runs it (design 0025, Phases 0 and 1; the
  version stays 0.1.0). A JDBC JobRepository in its own PostgreSQL schema `batch`, migrated by the
  kit's Flyway (`V6_0_0`, `V6_0_1`) and refused in-memory on the platform; `AdharSteps` over
  Batch 6's `ChunkOrientedStepBuilder` on the repository's transaction manager, with
  `FaultTolerance` retry/skip presets and a JDBC dead-letter table; the Kubernetes runner
  (`AdharBatchApplication`, `AdharBatchRunner`): one job per pod from `ADHAR_BATCH_*`, the
  scheduled time and business date from the owner Job (never `now()`), exit codes 0–7 for the
  Job's failure policy, a termination summary (v1, ≤ 3,584 bytes), an execution lease with
  heartbeat and stale-owner recovery, and a graceful stop that records STOPPED on SIGTERM;
  `@AdharBatchJob`/`@JobParam` parameter declarations, validated by the runner, with secret-like
  names refused and naming v1 (`RunIdentity`) shared with the CLI and the Console; in-JVM
  `BatchRunEvent`s; `KeysetPagingItemReaderBuilder` (checks the key is unique and non-null),
  `PostgresUpsertItemWriterBuilder` (`ON CONFLICT … DO UPDATE`), JSON Lines readers and writers,
  S3 readers and writers on Spring Cloud AWS 4.2 (RustFS, path-style; one object per committed
  chunk, a restart over changed input refused); `LocalPartitioning`, `SqlKeyRangePartitioner`
  and `ObjectPrefixPartitioner`; `BatchMdc` (the run in every log line) and
  `ItemObservationTracingFilter` (no span per item). The embedded scheduler launches
  synchronously under a renewed JDBC lock with the nominal fire time as identity. The runner, the
  scheduler and `BatchOperator.start` retry a PostgreSQL serialization conflict between two
  identities of one job created at once (`InstanceCreationRetry`). Usage and the
  full property reference are in `adhar-kit-batch/README.md`.
- **adhar-kit-batch** — in-service scheduling on Quartz, completed (design 0025 §5.20, KIT-Q.4–Q.7):
  D5 business calendars (`calendar.BusinessCalendar`, `BusinessCalendarParser`, shared with the
  runner) registered as `AdharBusinessCalendar` (fixed `serialVersionUID`), re-read every
  `adhar.batch.quartz.calendars.refresh-interval` and held to their triggers' zone;
  `BatchTriggers` (`fireNow`, `fireAt`, `cancel`, `list`), idempotent by run name; the 400-slot
  agreement check of converted Spring cron schedules (a difference only at a clock change, such
  as a nightly 01:30 in New York, warns once and counts `adhar.batch.scheduler.cron.dst.differences`
  instead of failing the start — R12, 2026-11-22); a start that finds another application's
  jobs under its `scheduler-name` fails (FQ4); `SchedulerMetrics` (`adhar.batch.scheduler.*`, both
  engines), the schedule report ConfigMap (`ScheduleReportWriter`, report v1), `batch.run` and
  `batch.trigger` in the MDC, and the run name on every `BatchRunEvent`. `RUN_PARAMETER` and
  `TRIGGER_KEY_PARAMETER` moved to `BatchScheduler`, `dnsLabel` to `SlotIdentity`.
- **adhar-kit-batch** — remote partitioning (design 0025 §5.10, Phase 2): `RemotePartitioning`
  builds the manager step with Spring Batch Integration in JobRepository-polling mode over the
  `jdbc` partition channel (`batch.INT_CHANNEL_MESSAGE`, migration `V6_0_2`; optional
  `spring-batch-integration` and `spring-integration-jdbc`), one message group per run identity;
  `ADHAR_BATCH_ROLE` `manager`, `worker` and `indexed` (`JOB_COMPLETION_INDEX`) with
  `@ConditionalOnBatchRole`; `PartitionWorker` serves partitions until the run completed;
  `StaleRequestGuard` and the manager's group clear keep a failed attempt's requests from running;
  the manager fences partitions still running when it stops waiting; `WorkerStopHandler` stops only
  a terminating worker's own partition, which the manager turns into a retryable failure;
  `adhar.batch.partition.{transport,grid-size,poll-interval,timeout}` and
  `adhar.batch.distribution` (`partitioned` | `chunked`). The runner now recovers
  an execution recorded FAILED or STOPPED whose steps are still running (a pod killed before its
  step stopped) instead of skipping every later run as a duplicate, at once when nobody holds its
  lease. A role, distribution or partition setting that does not bind (`ADHAR_BATCH_ROLE=leader`,
  a `JOB_COMPLETION_INDEX` that is not a number) exits 2 instead of 1.
  Every partitioned step the kit builds (local and remote) is split by `PartitionPlanSplitter`:
  the partitioner's output is recorded as the identity's plan before any partition, and restarts
  are split from it, so a manager killed between Spring Batch's two writes of a partition no longer
  restarts it with an empty range and completes with rows missing. Workers record themselves as
  their partition's `PartitionOwner`, and the manager's `WorkerLivenessWatch` fails a partition
  whose worker pod is gone, replaced or ended instead of waiting out the timeout. A scheduled gang
  member reads its owner as a Volcano Job: business date from
  `volcano.sh/cronjob-scheduled-timestamp`, attempt from `status.retryCount`.
- **adhar-kit-test-commons** — `@AdharBatchTest` (the real auto-configuration on a fresh database
  of a PostgreSQL 18.4 container, `@SpringBatchTest`, optional LocalStack S3), `RestartScenario`
  (fail at item N, restart, assert the same instance resumed and every row was written once),
  `FailureInjector` and `BatchContractAssertions` (`@AdharBatchJob` against
  `deploy/base/batchjob.yaml`, the 1Gi JVM floor, grace above the shutdown timeout).
  `PostgresTestContainer.platformInstance()` starts `postgres:18.4`.
- **adhar-kit-metrics** — OTLP metrics push: with `micrometer-registry-otlp` and
  `spring-boot-opentelemetry` on the classpath, `OTEL_EXPORTER_OTLP_[METRICS_]ENDPOINT`,
  `_HEADERS`, `OTEL_METRICS_EXPORTER` and `OTEL_METRIC_EXPORT_INTERVAL` configure
  `management.otlp.metrics.export.*`. Export stays off without an endpoint, for an exporter list
  without `otlp`, and for `grpc` (Micrometer speaks `http/protobuf`). A pod shorter than one
  scrape interval is still seen: the registry pushes when the context closes.
- **adhar-kit-logging** — `BatchJobLogger.startJob(name, context)`: every BATCH event of the run
  is logged with the context (`batch.*`, `k8s.job`) in the MDC, from whichever thread logs it.
- **adhar-kit-tracing** — outbound calls are traced and carry the trace context. The kit now
  supplies the `Propagator` (and depends on `spring-boot-micrometer-tracing`), so Boot's tracing
  observation handlers record into the kit's SDK: `RestClient`/`RestTemplate`/`WebClient` calls,
  Kafka sends and `@KafkaListener` receives (observation switched on by default), RabbitMQ,
  Lettuce commands and JDBC queries (datasource-micrometer, sanitized SQL, no parameter values)
  are spans, and W3C `traceparent` is injected/extracted. Incoming WebFlux requests get SERVER
  spans too; the servlet `TracingServerSpanFilter` defers to Boot's server observation instead
  of nesting a duplicate SERVER span.
- **adhar-kit-maven-plugin** — spec-first OpenAPI. `adhar:openapi` generates code from
  `api/v<major>/openapi.yaml` through openapi-generator 7.26.0 with three presets: `spring`
  (Spring MVC interfaces for Boot 4 - Jackson 3, JSpecify, Bean Validation, no default
  methods, so a missing operation is a compile error), `jaxrs` (Quarkus REST) and
  `spring-client` (`@HttpExchange` clients for calling another service through Dapr). Output
  lands in `<basePackage>.api.v<major>`, is byte-for-byte reproducible, is skipped when nothing
  changed, and the spec ships in the jar as `api/v<major>/openapi.yaml`. `adhar:openapi-lint`
  enforces the API contract: OpenAPI 3.0.x, a semantic `info.version` whose major is the
  directory's, every path under `/api/v<major>`, an operationId and a tag on every operation,
  `application/problem+json` for every 4xx/5xx, no `$ref` leaving the document.
  `adhar:openapi-diff` fails on a change that breaks a major's clients, compared with a git
  revision or a released jar (openapi-diff), and `adhar:catalog` declares a `kind: API` entity
  per major and the Component's `providesApis` in `catalog-info.yaml`.
- **adhar-kit-batch** — the ops commands and housekeeping (design 0025 Phase 3, KIT-3.x, D4, D13,
  A3.5, A3.6). A run pod with `ADHAR_BATCH_COMMAND` (`abandon`, `recover`, `stop`, `status`,
  `housekeeping`, `dlq-replay`) and `ADHAR_BATCH_EXECUTION_ID` carries out the command
  (`ops.BatchCommandRunner`) instead of the business job, as `adhar batch abandon|recover|dlq
  --replay` start it: an execution a live owner may hold is refused (exit 2 `owner-alive`) by the
  runner's own `RecoveryPolicy`, a worker exits 0 `skipped worker`, and the summary carries
  `command`, the execution acted on and an outcome with a reason. `ops.RepositoryHousekeeping`
  deletes the job's metadata older than `adhar.batch.retention.days` (`ADHAR_BATCH_RETENTION_DAYS`),
  keeping the newest `keep-last`, the newest restartable FAILED/STOPPED instance and any running
  one, after every COMPLETED run (a failure is logged and counted as
  `adhar.batch.housekeeping{result=failed}` and never changes the exit code) and on demand.
  `ops.DeadLetterReplayer` re-processes only one execution's unreplayed dead letters through the
  step's own processor and writer (`fault.DeadLetterReplayRegistry`, fed by `AdharSteps`), under
  the original step scope, and the command exits 3 while any stay rejected. `RunOutcome` gains a
  `Command`; `AdharSteps` and `AdharBatchRunner.Collaborators` take the new collaborators.
  Because Spring Batch 6 records a `stop` as STOPPED at once while the owner still works to its
  next chunk boundary, an ended execution whose lease is held counts as owned: `abandon`,
  `recover` and `dlq-replay` refuse it (`owner-alive`) and a run of its identity is a duplicate
  instead of a second writer, until the `RecoveryPolicy` finds the owner gone and releases the
  lease.
- **adhar-kit-batch** — the runner's Phase 3 guards (design 0025 §15, D5, D13, F16). Business
  calendars: with `ADHAR_BATCH_CALENDAR` (`adhar.batch.calendar`) a `schedule`, `dependency` or
  `backfill` run whose business date is not a business day exits 0 `skipped` `calendar`, a missing
  or invalid calendar exits 2 `calendar-file`, through the one D5 parser the Quartz engine uses.
  Control totals: `AdharChunkStepBuilder.controlTotals(ControlTotals)` checks, when the step ends,
  that every item read was written, filtered or skipped and that the counts equal what the job
  expects, on the totals of the whole identity (carried in the step's ExecutionContext with each
  commit); a mismatch is `ControlTotalsException`, exit 3, reason `control-totals`. The
  version-safe restart guard (`runtime.RestartGuard`): a restart, or a recovery, of an identity
  whose executions ran a step the job no longer has exits 2 `definition-changed` and changes
  nothing (`adhar.batch.restart.definition-check=warn` restarts anyway); a partition
  (`<worker>:<partition>`) is judged by its worker step, so a renamed worker is caught too. A
  remote partition's control-totals mismatch reaches its manager from the recorded exit
  description (`ControlTotalsException.recorded`), so the run exits 3 `control-totals` there too.
- **adhar-kit-parent** — manages `adhar-kit-maven-plugin` with `openapi-lint` (validate) and
  `openapi` (generate-sources) executions: a service declares the plugin and nothing else.
  JaCoCo no longer counts generated models (`**/api/v*/model/**`, `**/client/v*/model/**`).
- **adhar-kit-commons** — API versioning on Spring Framework 7's built-in API versioning. The
  version is the major in the path (`/api/v<major>/...`); every response below it carries
  `API-Version` (the shipped spec's `info.version`); a deprecated major
  (`adhar.commons.api-versioning.versions.v<major>.deprecated|sunset|successor`) answers with
  RFC 9745 `Deprecation`, RFC 8594 `Sunset` and a `successor-version` `Link` through
  `StandardApiVersionDeprecationHandler`; an `API-Version` request header naming another major
  is a 400 problem; `GET /api` lists the versions and `GET /api/v<major>/openapi.yaml` serves
  the shipped spec with an ETag. Errors under `/api/v<major>` are RFC 9457
  `application/problem+json` (`adhar.commons.exception-handler.problem-details`:
  `versioned-api` | `always` | `never`); `ProblemDetails` writes the same body outside MVC.
- **adhar-kit-docs** — Swagger UI shows the shipped `api/v<major>/openapi.yaml` (served by
  adhar-kit-commons) instead of the document derived from the code. The default `OpenAPI` bean
  is titled after `spring.application.name`, versioned after the build, and backs off when the
  application defines its own.

- **adhar-kit-batch** — remote chunking (design 0025 §5.11, KIT-4.1; the version stays 0.1.0).
  `RemoteChunking.step(...)` builds a chunk step whose role follows the pod: with
  `ADHAR_BATCH_DISTRIBUTION=chunked` the manager (`manager`, or `indexed` at index 0) reads and
  publishes each chunk to the run's RabbitMQ request queue, and workers (`worker`, or any other
  index) process and write it and answer on the reply queue. Anywhere else it is Batch 6 local
  chunking. The connection comes only from `ADHAR_BATCH_CHUNKING_{REQUESTS,REPLIES}_<key>` and
  `ADHAR_BATCH_CHUNKING_PASSWORD`, and `ADHAR_BATCH_CHUNKING_TIMEOUT` bounds the wait for replies.
  Chunks are published persistent with publisher confirms, and the kit never declares a queue.
  Workers acknowledge on a transacted channel, after the chunk's database transaction commits. A
  failing chunk is retried once, then dead-lettered with its reason, and the step fails. Replies
  from another execution, duplicates and unreadable replies are discarded. A restart reads on from
  the committed reader state. A pod that cannot take its part fails closed with exit 2: a missing
  or contradictory connection variable gives the new reason `chunking-connection`; a `single` role,
  a job without a `RemoteChunking` step, or missing `spring-batch-integration` /
  `spring-integration-amqp` gives `unsupported`. This replaces the `unsupported-distribution`
  refusal. New properties: `adhar.batch.chunking.{timeout,throttle-limit,poll-interval,local-threads,trusted-packages}`.
  Remote partitioning's worker beans are no longer created in a chunked run's pods.
- **adhar-kit-batch** — OpenLineage events (design 0025 §5.11, D11, KIT-4.2), with
  `io.openlineage:openlineage-java` 1.56.0 (optional, managed in `adhar-kit-bom`) and
  `OPENLINEAGE_URL` set. Each job execution sends START, then COMPLETE, FAIL or ABORT, through the
  client's HTTP transport to `OPENLINEAGE_URL` + `OPENLINEAGE_ENDPOINT`, with
  `Authorization: Bearer $OPENLINEAGE_API_KEY`. The job is named `<ADHAR_BATCH_NAME>.<job>` in
  `OPENLINEAGE_NAMESPACE`. Inputs and outputs come from the kit's own readers and writers:
  `postgresql://<host>:<port>/<db>.<schema>.<table>` from the keyset reader and the upsert writer,
  and `s3://<bucket>/<prefix>` from the S3 reader and writer. Emission is asynchronous and bounded,
  counted in `adhar.batch.lineage.events{result=sent|failed|dropped|unsent}`, and never changes the
  exit code. Stopping waits at most `adhar.batch.lineage.flush-timeout`. New properties:
  `adhar.batch.lineage.{flush-timeout,request-timeout,queue-capacity}`.

### Changed

- **Every non-Spring runtime is real and tested (the kit stays 0.1.0).** The starter's facade now
  works the same on Quarkus, Micronaut, Helidon SE, Helidon MP, Vert.x and a plain `main`:
  metrics into Micrometer, spans through OpenTelemetry, circuit breakers from Resilience4j, health,
  logging, cache, config and utilities. The per-framework adapter packages (`quarkus`, `micronaut`,
  `helidon`, `vertx` in adhar-kit-metrics, -tracing, -resilience and -health) were excluded from
  compilation, so outside Spring every facade had fallen back to a no-op; they are gone, replaced
  by one framework-neutral implementation each: `MicrometerMetricsService` (the container's
  `MeterRegistry`, else Micrometer's global registry), `OpenTelemetryTracingService` (the
  container's `OpenTelemetry`, else `GlobalOpenTelemetry`, looked up per span; never installs a
  global), `Resilience4jCircuitBreakerService` (which `SpringCircuitBreakerAdapter` now extends)
  and `RegistryHealthService`. `MetricsFacade`, `TracingFacade`, `CircuitBreakerFacade` and
  `HealthFacade` take that service, the registry or the `OpenTelemetry` in their constructors.
  `AdharFacadeBindings.bind(facade, meterRegistry, openTelemetry, circuitBreakerRegistry)` hands a
  container's own instances to the facade; the starter's integrations call it:
  `cdi.CdiAdharFacadeProducer` (one producer for ArC and Weld; replaces
  `quarkus.QuarkusAdharFacadeProducer` and `helidon.HelidonAdharFacadeProducer`),
  `micronaut.MicronautAdharFacadeFactory` (its bean definitions are now generated into the jar by
  micronaut-inject-java, so Micronaut actually finds it; Micronaut 5 at runtime),
  `helidon.HelidonSeBootstrap` and `vertx.VertxAdharFacadeBootstrap`. Runtime integration tests in
  the new, never-published `adhar-kit-it` modules start each runtime and check the same contract.
- **`FrameworkDetector` detects by declaration, not by classpath.** Spring Boot jars (the
  starter's own dependencies) and vertx-core (fabric8's HTTP client) are on every starter
  application's classpath, so the old Spring-first class check reported `SPRING_BOOT` on Quarkus,
  Micronaut, Helidon and Vert.x. Now each runtime's integration point calls
  `FrameworkDetector.declare(...)`: a `SpringApplicationRunListener` registered in
  `META-INF/spring.factories` (any started `SpringApplication`), the CDI producer (Quarkus by ArC's
  `BeanManager`, Helidon MP), the Micronaut factory, the Helidon SE and Vert.x bootstraps. Until
  something declares, only runtimes the kit never brings count as classpath evidence (Quarkus,
  Micronaut, Helidon, in that order), then a Vert.x context thread, then `OTHER`. A container
  framework replaces a Vert.x declaration; otherwise the first declaration stands.
  `resetDetection()` became `resetForTesting()`; `declaredFramework()` is new. adhar-kit-docs'
  `OpenApiAnnotationProcessor.detectFramework()` follows `FrameworkDetector`.
- **Module switches outside Spring.** `adhar.kit.modules.<id>[.enabled]=false` is read from system
  properties, environment variables (`ADHAR_KIT_MODULES_<ID>`) and MicroProfile Config (Quarkus
  `application.properties`, Helidon MP `microprofile-config.properties`); the Micronaut factory
  reads the `Environment` first. `AdharFacade.getInstance()` applies them
  (`AdharModuleAccess.fromConfiguration()`), where before every module was on outside Spring.
- **adhar-kit-docs on Quarkus, Helidon MP and Micronaut.** `AdharOasFilter`, a MicroProfile
  OpenAPI `OASFilter` named by `mp.openapi.filter`, adds the `adhar.docs.*` info, servers and
  security schemes to the document SmallRye OpenAPI generates (tested at Quarkus' `/q/openapi` and
  Helidon MP's `/openapi`). `MicronautOpenApiIntegration.mergedOpenApi(...)` /
  `mergedOpenApiYaml(...)` read the document micronaut-openapi writes to `META-INF/swagger` and
  apply the same settings (tested against a document the processor generated). `OpenApiOverlay`
  holds the shared rules: configured fields replace generated ones, existing servers, schemes and
  requirements are kept, paths and schemas are never touched. `QuarkusOpenApiIntegration` /
  `MicronautOpenApiIntegration` lost `createFromAnnotation`, `createDefault` and
  `isQuarkusAvailable` / `isMicronautAvailable`, which only built a document nothing served;
  `overlayFor(Class, …)` takes `@EnableOpenApiDocs` instead. New optional dependencies:
  `microprofile-openapi-api` 4.2 and `microprofile-config-api` 3.1.3.

- **Dependencies to their newest stable releases (2026-12-17; the kit stays 0.1.0).** Spring Boot
  4.2.0, Spring Cloud 2026.0.0, Spring AI 2.1.0 and Spring Cloud AWS 4.2.2 were already the newest.
  Raised: Quarkus 4.0.2.1, Micronaut platform 5.2.10, Helidon 4.5.8, Vert.x 5.2.4, fabric8
  kubernetes-client 8.0.0, Dapr SDK 1.19.3, Temporal SDK 1.42.0, gRPC 1.86.0 / protobuf 4.37.0
  (adhar-kit-grpc; elsewhere Boot's gRPC wins), CloudEvents 5.1.0, LangChain4j 1.25.0, springdoc
  3.3.0, WireMock 3.13.3, jasypt-spring-boot 6.0.0 (was 3.0.5, a Boot 2 line), Resilience4j 2.4.0,
  AWS SDK 2.61.1, Google Cloud libraries-bom 26.96.0, REST Assured 7.0.0, Apache POI 6.0.1, iText
  5.5.13.7, commons-collections4 4.6.0, Nimbus JOSE+JWT 10.11.1, JJWT 0.13.0, datasource-micrometer
  2.3.1, OpenRewrite 8.90.4 (rewrite-spring 6.37.1, migrate-java 3.42.1, testing-frameworks 3.44.0,
  rewrite-maven-plugin 6.46.1), openapi-generator 7.28.0 with swagger-parser 2.1.49 / swagger-core
  2.2.56, handlebars 4.6.1, JGit 8.0.0, maven-plugin-tools 3.16.0, ASM 9.11.1, plexus-utils 4.3.0,
  the Maven wrapper 3.3.4 running Maven 3.10.3, and the CVE floors BouncyCastle 1.87, lz4-java
  1.16.0, Guava 33.8.0-jre and snappy-java 1.1.10.12.
- **Lombok is the stable 1.18.48** that Boot 4.2.0 manages, not `edge-SNAPSHOT`; the
  projectlombok.org edge repository is gone from every POM, and `adhar-kit-bom` no longer hands
  downstream services a snapshot.
- **adhar-kit-kubernetes / metrics / tracing — fabric8 8.0.0, and the Kubernetes client builds
  again.** Through fabric8 7.x the client could not be constructed at all on this parent: its default
  HTTP client is the Vert.x 4 one, the parent manages Vert.x 5, and `KubernetesClientBuilder.build()`
  failed with `NoSuchMethodError: WebClientOptions.setMaxPoolSize` — the tests asserted that failure
  as "fails gracefully". fabric8 8 defaults to its Vert.x 5 client (and Jackson 3); the modules take
  the version from `adhar-kit-bom` instead of a hard-coded 7.3.1, and the tests now assert the client
  builds with the configured master URL and namespace.
- **adhar-kit-resilience** depends on `resilience4j-spring-boot4` (package
  `io.github.resilience4j.springboot`) instead of `resilience4j-spring-boot3`: Spring Cloud
  CircuitBreaker 5.1 already brought the Boot 4 module, so applications carried both. The nested
  `@ImportAutoConfiguration` and the `afterName` ordering name only the Boot 4 classes.
- **adhar-kit-tracing** no longer overrides `opentelemetry-instrumentation.version` with 2.29.0, which
  made the module import an instrumentation BOM four releases behind the parent's 2.34.0.
- **adhar-kit-persistence** — the QueryDSL annotation processor gets `jakarta.persistence-api` at Boot's
  `${jakarta-persistence.version}` (3.2.0, JPA of Hibernate 7) instead of 3.1.0.
- **Held back:** OpenTelemetry stays 1.68.0 (instrumentation 2.34.0, the newest, is built on it; 1.69.0
  exists); OkHttp stays 4.12.1 from Spring Cloud Commons (OkHttp 5's `okhttp` artifact is an empty
  Kotlin Multiplatform marker for Maven, and pinning 5 beside Spring Cloud's 4.12 would put two copies
  of `okhttp3` on the classpath); `io.kubernetes:client-java` follows spring-cloud-kubernetes 5.1.0
  (27.0.1, so the 27.0.0 pin is retired; 28.0.0 exists); Helidon 27 compiles for Java 27; the plugin's
  Maven API stays 3.9.9 because it sets the plugin's `requiredMavenVersion`; JUnit, Mockito, AssertJ,
  Testcontainers, Jackson, Micrometer, Kafka and the Maven plugins Boot manages stay at Boot 4.2.0's
  versions.
- **adhar-kit-rewrite** — the "migrate to 4" recipes set the newest release of that line: Helidon
  4.5.8, Micronaut 4.10.26, Vert.x 4.5.37.

- **Build time: a full `mvn clean install` takes ~5 min, was ~10 min** (12-core laptop,
  6874 tests). adhar-kit-batch is on the reactor's critical path, and its tests ran one class
  at a time for 9 minutes: test classes now run in parallel JVMs (`surefire.forkCount` in the
  parent, 1 per module by default since `-T 2C` already builds modules in parallel, 4 in batch;
  failsafe the same), and AQ.1 once-per-slot is one class per engine
  (`OncePerSlotSimpleTestContainerTest`, `OncePerSlotQuartzTestContainerTest`) so its two
  two-minute windows overlap. Two unit tests no longer wait out timeouts for things they never
  start: `DaprAutoConfigurationTest` the 30 s Dapr sidecar wait, `AdharTracingAutoConfigurationTest`
  the OTLP exporter flush. New `-Pfast` profile for the inner loop: unit tests only, no
  container tests, `*IT` or coverage gate (~1.5 min).
- **Spring Boot 4.2.0** (was 4.1.0; Spring Framework 7.1.0, Spring Batch 6.1, Spring Security 7.2,
  Spring Data 2026.1, Micrometer 1.18 / Tracing 1.8, Logback 1.6). Aligned with it: Spring Cloud
  2026.0.0 (config, kubernetes and resilience, which still imported the Boot 3.5 train 2025.0.0),
  Spring AI 2.1.0, springdoc 3.2.1, OpenTelemetry 1.68.0 with instrumentation 2.34.0.
- **Version pins that overrode Boot** were removed so modules inherit Boot's versions:
  `micrometer.version` (metrics), `micrometer-tracing.version` (tracing), `caffeine.version`
  (cache), `graphql-java.version` (parent), and logging's hard-coded `spring-framework-bom` 7.0.8
  now follows `${spring-framework.version}`.
- **CVE floors retired** in adhar-kit-parent because Boot 4.2.0 ships at or above each fixed version
  (an explicit pin would now downgrade it): Spring Framework, Tomcat, Netty, both Jackson lines,
  HttpCore5 and the PostgreSQL driver. BouncyCastle, lz4-java, snappy-java (Kafka 4.4 still brings
  the vulnerable versions), Guava and the Kubernetes client stay pinned.
- **adhar-kit-docs** moved to Jackson 3 (`tools.jackson`): springdoc 3.2 / swagger-core 3 dropped
  Jackson 2. `AsyncApiDocument`, `getRoot()` and `OpenApiDiffService.diff(JsonNode, JsonNode)` now
  use `tools.jackson.databind.JsonNode` — a source change for callers of those methods.
- **adhar-kit-tracing** — `opentelemetry-exporter-zipkin` is pinned to its final release, 1.64.0
  (OpenTelemetry stopped publishing it; Boot 4.2 dropped OTel Zipkin export). A new test sends a
  span through it on the current SDK. Prefer OTLP.
- **adhar-kit-batch** — moved off APIs Spring Batch 6.1 deprecated for removal (the module builds
  with `-Werror`): `getInstanceId()` → `getId()`, `getJobExecutionId()` →
  `getJobExecution().getId()`, `Step.STEP_TYPE_KEY` → `BatchConstants.BATCH_STEP_TYPE`, the
  `TaskExecutorPartitionHandler(Step, TaskExecutor)` constructor, and a deferred
  `PagingQueryProvider` instead of `setQueryProvider`. The CSV/JDBC builder helpers still return
  the builder although 6.1's `beanMapped()`/`fieldSetMapper()`/`delimited()` return stages.
  Spring Batch 6.1 leaves a step's observation registry `null` when none is set (Micrometer treats
  it as the no-op registry).
  The batch tests and test-commons' `RestartScenario` are off them too (`StepExecution(long, String,
  JobExecution)`, `FlowStep(JobRepository)`, `getJobExecution().getJobParameters()`,
  `JobRepository.getStepExecution(long)`), so nothing in the build uses an API removed in Batch 7.
- **adhar-kit-test-commons** — `MockRestServer.create(RestClient.Builder)` added (bind before
  building the client); `create(RestTemplate)` is deprecated for removal, as Spring Framework 7.1
  deprecated `RestTemplate`. The module's own tests use `RestClient`.
- **adhar-kit-parent** — Maven plugins follow Boot 4.2.0. The parent redefined Boot's
  `maven-{compiler,surefire,failsafe,enforcer,source,javadoc,deploy}-plugin.version` and
  `versions-maven-plugin.version` at older releases, which overrode Boot's (compiler 3.14.0
  instead of 3.16.0, surefire/failsafe 3.5.3 instead of 3.6.1, …); they are removed.
  `native-maven-plugin.version` follows Boot's Native Build Tools (1.1.18, was 1.1.2). Plugins
  Boot does not manage: JaCoCo 0.8.16 (was 0.8.13, which predates official Java 25 support),
  release 3.3.1, gpg 3.2.8, central-publishing 0.12.0; the root `release` and `coverage` profiles
  use the same versions.
- **Spring Cloud AWS** stays on 4.2.2, the newest release (built against Boot 4.0/4.1). It is
  verified on Boot 4.2.0 by `S3ResourceSpikeTest` (auto-configuration, `S3Template`, `s3://`
  resources against RustFS) with every Spring artifact resolving to Boot 4.2.0's versions.

- **Quarkus 4.0.1** (was 3.37.0) — the optional Quarkus integration now builds against the Quarkus
  4 platform (Java 21+, CDI 5, Vert.x 5, Netty 4.2, Jackson 3). `quarkus.version` is defined once in
  `adhar-kit-parent` instead of in each of the seven modules that import `quarkus-bom`. Quarkus apps
  must be on 4.0+; `quarkus-latest` in adhar-kit-rewrite now migrates 3.x apps to 4.0.
- **adhar-kit-cache** — dropped the `netty-bom` 4.2.15 import that only existed to beat Quarkus 3's
  Netty 4.1; it now held the module below the parent's Netty 4.2.17 CVE floor.
- **adhar-kit-starter** — imports `hibernate-platform` ahead of `quarkus-bom`: Quarkus 4 manages
  `hibernate-models` 1.3 for ORM 8, which would otherwise load against Spring Boot's ORM 7.4.

- **adhar-kit-batch** — a pod that carries `ADHAR_BATCH_DISTRIBUTION` is in Kubernetes mode
  whatever `ADHAR_BATCH_MODE` / `adhar.batch.mode` says, so a variable injected through the job's
  `env` or an un-prefixed `envFrom` Secret cannot hand the pod to Spring Boot's job runner. The
  runner no longer logs `OPENLINEAGE_*` variables: lineage is now emitted (KIT-4.2, under Added).
- **adhar-kit-batch** — `adhar-kit-starter` carries it as optional: a service without jobs gets
  no batch beans and no batch tables. Properties renamed directly, without aliases (the kit
  deprecates nothing): `table-prefix` → `repository.table-prefix`, `default-chunk-size` →
  `chunk.size`, `default-page-size` → `page.size`, `max-retries` → `retry.max-attempts`;
  `max-concurrent-jobs` and `retry-on-failure` are removed with the asynchronous launcher.
  `RetryableStepBuilder` is replaced by `AdharSteps`/`FaultTolerance`, `BatchOperator` works on
  `JobExecution`s (and gains `recover`); it and `AdharJobExecutionListener` take the
  `JobParameterSpecRegistry`, so a `sensitive` parameter is masked at DEBUG too; the duplicate
  `adhar.batch.job.*`/`adhar.batch.step.*` meters are gone (Spring Batch's `spring.batch.*`
  remain), and `metrics.BatchMetrics` is `telemetry.BatchProgressMetrics`.
- **adhar-kit-commons** — `ApiVersionInterceptor` is no longer the versioning mechanism: it
  acts only outside `/api/v<major>`, where its legacy headers and the opt-in
  `validate-request-version` check are unchanged. The contract check under `/api/v<major>` is
  `adhar.commons.api-versioning.reject-mismatched-major` (default `true`).
- **adhar-kit-graphql** — `graphql-java` is optional, as Spring GraphQL already was, so
  `adhar-kit-starter` no longer puts it into every service. Every graphql-java release up to
  26.1 shades its own Guava 32.1.2-jre (HIGH CVE-2026-102554), which no version pin reaches.
  The module was already inert without Spring GraphQL; a service with a GraphQL API adds
  `spring-boot-starter-graphql`, which brings both.

### Deprecated

- **adhar-kit-commons** — `@ApiVersion` and `ApiVersionInterceptor`: an interceptor cannot
  route between versions (two handlers on one path fail with an ambiguous mapping); version
  the API by path. `@ApiVersion` still marks a single endpoint deprecated and gains
  `deprecationDate`.

### Fixed

- **adhar-kit-starter on Helidon MP** — `adhar-kit-rewrite` brought
  `rewrite-core`'s gizmo 1.0.11.Final and with it `org.jboss:jandex` 2.4.2, the same
  `org.jboss.jandex` packages as Jandex 3 under another coordinate: Helidon MP's Weld failed to
  start (`NoSuchMethodError ClassInfo.annotationsMap()`). adhar-kit-rewrite now declares gizmo
  1.10.1 (Jandex 3), the version the starter's tests already ran rewrite against.
- **adhar-kit-starter** — `VertxAdharFacadeBootstrap.installInto(...)` / `from(...)` always threw
  `IllegalArgumentException: Invalid type for shareddata data structure`: a Vert.x local map holds
  only immutable values and `Shareable`s, so the facade is now stored in a `Shareable` holder.
- **adhar-kit-resilience** — `executeWithFallback` ran the fallback inside the circuit breaker, so
  failures answered by a fallback never counted and the circuit never opened; failures now count
  and an open circuit goes straight to the fallback.

- **adhar-kit-metrics** — `AdharMetrics.setGauge(...)` and `AdharMetrics.gauge(...).value(...)`
  registered the gauge on a holder only Micrometer referenced, and Micrometer holds a gauge's
  state weakly: after the next GC the gauge read `NaN` (it failed `AdharMetricsTest` on a loaded
  build). A second call also never changed the value, since Micrometer returns the gauge
  registered first. Each gauge now keeps one strongly held value that every call updates, and
  `value(...)` applies the builder's description and base unit, which it dropped.
- **adhar-kit-commons** — on Spring Boot 4.2 (Spring Framework 7.1) a problem detail could leave
  without `instance`: 7.1 no longer fills in a missing one with the request path, so a service
  with `spring.mvc.problemdetails.enabled=true` (every scaffolded Spring service) answered an
  unknown path with `{"detail":…,"status":404,"title":"Not Found"}` and its API test failed.
  `ProblemDetailsResponseAdvice` now gives every `ProblemDetail` written through Spring MVC —
  Spring Boot's handler, a controller's, an `ErrorResponseException`'s, and an `ErrorResponse`
  it converts — the request path as `instance` when it has none, whatever
  `adhar.commons.exception-handler.problem-details` says; an `instance` already set is kept.
- **adhar-kit-parent** — JaCoCo no longer tries to instrument JSqlParser (brought in by
  adhar-kit-tracing's datasource-micrometer-opentelemetry), whose token manager it cannot fit in
  a method: every test JVM of a service with a DataSource printed a `MethodTooLargeException`.
- **adhar-kit-batch** — `ControlTotals` failed a correctly recovered restart on Spring Batch 6.1
  with "N item(s) unaccounted for" (non-retryable): after a non-skippable failure in the
  item-by-item write scan, 6.1 resumes right after the committed items and reads the rest of the
  chunk again, but the kit had committed the chunk's full read count. Commits now carry only reads
  whose outcome is committed; the end-of-step check is unchanged. (Batch 6.0 lost those items on
  restart instead; 6.1 no longer does, and the test now pins that.)
- **adhar-kit-logging** — on Spring Boot 4.2 (Logback 1.6) the kit's `logback-spring.xml` would have
  produced NO appenders: Logback 1.6 no longer evaluates `<if condition="...">` (Janino) and runs
  neither branch. All 14 conditionals now use `<condition class="...PropertyIsTrueCondition">`
  (same case-insensitive `"true"` test, no Janino). The Janino dependency is gone (Boot stopped
  managing it) and `AdharLoggingProperties.janinoAvailable` is deprecated.

- **adhar-kit-starter** — `@Inject AdharFacade` failed in every Quarkus app with
  `AmbiguousResolutionException`: ArC picked up the Helidon producer and the Micronaut factory
  method (a scoped method is a producer in ArC) alongside the Quarkus producer. Both are now CDI 5
  `@Reserve` beans, so the Quarkus producer wins; CDI 4 containers ignore the annotation.
- **adhar-kit-cache** — `QuarkusCacheAdapter` did not compile against Quarkus (`Cache.get` returns
  a `Uni`). Rewritten on the backend operations: `put` overwrites instead of being a no-op for an
  existing key, a miss is no longer cached as `null`, `putIfAbsent` is atomic, per-entry TTL is
  honoured (with `per-item-expiration=true`), `size` works for Caffeine, and `quarkus-redis-cache`
  stays optional.
- **adhar-kit-metrics** — the Prometheus post-processor was conditional on the removed
  `io.micrometer.prometheus` registry and never registered; it now keys on
  `io.micrometer.prometheusmetrics`.
- **adhar-kit-rewrite** — `MigrateToQuarkusLatest` renamed `quarkus.http.port`/`host` to
  `quarkus.rest.port`/`host`, which do not exist, silently dropping an app's port and host.

- **adhar-kit-batch** — an item a fault-tolerant step skipped in `write` lost its dead letter:
  Spring Batch 6 finds the failing item by writing the chunk again item by item and marks that
  item's transaction rollback-only, which rolled the dead letter back with it.
  `DeadLetterSkipListener` (which now takes the steps' transaction manager) writes write-phase
  dead letters in a transaction of their own.
- **adhar-kit-batch** — `dlq-replay` wrote an item twice when a restart had dead-lettered it a
  second time: a write-phase dead letter commits on its own during the scan, so a step that failed
  before the chunk committed kept it, and the restart scanned the chunk again under a new
  execution. `ops.DeadLetterReplayer` now writes once per item across the executions of one
  JobInstance (same step name, same item type and JSON value, member order and whitespace aside,
  compared by SHA-256): the twins are
  claimed in the write's transaction, marked replayed with `REPLAY_EXECUTION_ID` set to the
  replaying execution, and counted as `duplicates` in the summary (`DeadLetterReplayer.Result`
  gains `duplicates`). Rows of different steps or instances, different items with the same key,
  and equal rows of one execution are never merged. No schema change.
- **adhar-kit-batch** — with the engine `quartz`, two services without `spring.application.name`
  that shared one `adhar.batch.quartz.scheduler-name` and database deleted each other's Quartz jobs
  and triggers: the owner recorded on a job fell back to the scheduler's name, so each start read
  the other's jobs as its own retired ones. `QuartzConfiguration` now refuses the start when
  `spring.application.name` is unset or blank, naming the property; a service that sets it behaves
  as before. A service that already ran unnamed must take its `scheduler-name` as its
  `spring.application.name`: that is the owner its stored jobs carry, and the refusal says so.
- **adhar-kit-batch** — a configured Quartz trigger's `parameters`
  (`adhar.batch.quartz.triggers.<job>[n].parameters.*`) no longer fail the start with
  "`<name>` is not a parameter of this job; it accepts []". The engine validates its triggers in
  its own `afterSingletonsInstantiated`, which ran before `JobParameterSpecRegistry`'s (the
  callbacks follow bean registration order, and `QuartzConfiguration` is imported ahead of the
  registry), so every job looked undeclared. The registry now collects its declarations at the
  first lookup when that comes first. Found scaffolding `springboot-web-service` with in-service
  batch jobs, whose triggers name the sample job's `cycle`.
- **adhar-kit-commons** — Spring MVC's own exceptions no longer turn into a 500 behind
  `SpringGlobalExceptionHandler`'s catch-all: a path nothing maps is a 404 (the templates
  documented "answers 404, which adhar-kit reports as a 500"), a wrong method a 405 with
  `Allow`, media types 415/406, an unreadable body or a parameter of the wrong type a 400,
  `ResponseStatusException` its own status, and Spring's built-in parameter validation a 400
  with field errors.
- **adhar-kit-core, -docs, -config, -grpc, -health, -kubernetes, -persistence, -resilience,
  -analytics, -perf-profiler, -starter** — no longer ship an `application.properties`. Spring
  loads the first one on the classpath, so in a service configured with `application.yml`
  alone, whichever of these jars came first became the service's configuration
  (`spring.application.name=adhar-kit-perf-profiler`, persistence's JPA settings). Defaults
  belong to the modules' `@ConfigurationProperties`.

- **adhar-kit-metrics / adhar-kit-tracing** — inside a pod, a hard-coded
  `deployment.environment=local` in `OTEL_RESOURCE_ATTRIBUTES` (older scaffolds' base Rollout)
  no longer labels every environment `local`: the environment comes from `ADHAR_ENVIRONMENT`,
  else the namespace, for metrics, logs and the trace resource.

- **adhar-kit-cache** — Redis/Valkey caching now works as a Spring Boot auto-configuration:
  it reuses Spring Boot's Redis connection (`spring.data.redis.*`), registers before Boot's
  cache auto-configuration, stores typed JSON (a cache hit used to come back as a
  `LinkedHashMap` and fail with `ClassCastException`), and becomes the `@MultiLevelCache` L2.
- **adhar-kit-cache** — Kafka cache synchronization is opt-in (`adhar.cache.kafka.enabled`).
  Kafka on the classpath no longer replaces the application's Kafka beans (its
  `KafkaTemplate` and listeners), each instance consumes in its own group so every instance
  is notified, remote operations are no longer re-published (instances echoed them
  indefinitely), topics are actually created, and bootstrap servers default to
  `spring.kafka.bootstrap-servers`.
- **adhar-kit-cache** — no longer ships an `application.properties` (it set
  `spring.application.name=adhar-cache-starter` in applications without their own).
- **adhar-kit-bom** — `adhar-kit-cache` was listed under the wrong groupId.
- **adhar-kit-tracing** — no longer uses semconv's removed `ResourceAttributes`; every
  service failed at startup with `NoClassDefFoundError` under Spring Boot 4.1.
- **adhar-kit-persistence** — a service without a database (no `spring.datasource.url`)
  starts: JDBC/JPA auto-configuration is switched off with a log line. The facade no longer
  fails startup choosing between itself and the real `PersistenceService`.
- **adhar-kit-event-sourcing** — the event store defaults to in-memory; `jpa` is chosen
  explicitly, falls back when there is no `EntityManagerFactory`, and registers its entities.
- **adhar-kit-ai** — model providers (OpenAI, Ollama, Anthropic) are optional; OpenAI's
  auto-configuration refused to start any service without an API key.
- **adhar-kit-security** — one filter chain (the OAuth2 chain displaced the main one), the
  JWT decoder only when an issuer/JWK set is configured, health/info endpoints open for
  Kubernetes probes, CSRF off by default for the stateless API, and a single CORS source
  that does not combine credentials with the `*` origin.

### Security

- **adhar-kit-parent** — security floors in `dependencyManagement` that every module and
  every service on the parent inherits: Guava 33.7.2-jre (HIGH CVE-2026-102554; the Vert.x
  BOM managed it at 32.1.2-jre, below the 33.4.0-jre adhar-kit-core asked for) and
  snappy-java 1.1.10.9 (HIGH CVE-2026-108106 and CVE-2026-93451, brought at 1.1.10.7 by
  kafka-clients 4.2.1). adhar-kit-core takes Guava's version from the parent instead of
  declaring its own.
- **Trivy scan clean** (HIGH/CRITICAL, every jar the modules resolve at compile/runtime scope,
  optional dependencies included) after these fixes, found by scanning after the Boot 4.2 upgrade:
  - cache, health, metrics, resilience, starter and logging import `spring-boot-dependencies`
    ahead of `quarkus-bom`, as tracing already did. The Quarkus BOM had pinned them to Spring
    Framework 7.0.7 (CRITICAL CVE-2026-47884, -47890, -47892; HIGH CVE-2026-41842, -41845,
    -41850) and Micrometer 1.16.0 (HIGH CVE-2026-40983, -40984) instead of Boot's 7.1.0 / 1.18.
    In the starter it also goes ahead of `hibernate-platform`, which manages Micrometer 1.16.0.
  - graphql-java 26.2 (Boot 4.2.0 manages 26.1): its shaded Guava is 33.8.0-jre, no longer
    32.1.2-jre (HIGH CVE-2026-102554).
  - adhar-kit-persistence and the BOM move QueryDSL to OpenFeign's maintained fork
    (`io.github.openfeign.querydsl` 7.8.x, same `com.querydsl` packages): `com.querydsl`
    5.1.0 has HIGH CVE-2024-49203 and no fixed release. A service that takes `querydsl-jpa`
    from the kit BOM changes the groupId (and drops the `jakarta` classifier on querydsl-jpa).
  - adhar-kit-analytics: opencsv 5.12.0 (commons-beanutils 1.11.0; 1.9.4 had HIGH
    CVE-2025-48734).
  - adhar-kit-maven-plugin: handlebars 4.5.8 over openapi-generator's 4.3.1 (HIGH
    CVE-2026-55760; checked against its handlebars templating engine) and
    maven-plugin-testing-harness 3.5.1 (test only; 3.3.0 brought plexus-archiver 2.2, HIGH
    CVE-2023-37460).
  - Left: `docker-java-transport-zerodep` 3.7.1 (the newest, test classpath only, via
    Testcontainers) shades httpcore5 5.3.6 (HIGH CVE-2026-54399, -54428). It ships in no
    service image.

## [1.0.0] - 2026-04-04

### Platform

- Java 25 baseline with records, sealed interfaces, virtual threads, pattern matching
- Spring Boot 4.1.0 with Spring Framework 7.1.0
- Spring Cloud 2025.0.0
- Quarkus 3.21+ and Micronaut 4.8+ framework support
- 28 production-ready modules with unified AdharFacade entry point
- 40+ convenience shortcuts on AdharFacade for common operations
- CloudEvents 1.0 specification across all event-producing modules
- Auto-metrics collection (JVM, persistence, cache, messaging, HTTP) via PlatformMetrics
- Apache License 2.0

### Core Modules (TIER-1)

- **adhar-kit-commons** - Framework detection, base utilities, AdharCloudEvent record
- **adhar-kit-core** - ID generation (UUID/short/snowflake), JSON, retry with backoff, async execution
- **adhar-kit-resilience** - Circuit breaker, retry, rate limiter, bulkhead, time limiter via Resilience4j 2.3.0
- **adhar-kit-metrics** - Micrometer 1.15 metrics with PlatformMetrics, @Measured annotation, JVM auto-collection
- **adhar-kit-tracing** - OpenTelemetry 1.51 distributed tracing with Zipkin and OTLP exporters
- **adhar-kit-logging** - Structured JSON logging with MDC context, Logstash encoder 8.1
- **adhar-kit-cache** - Caffeine 3.2 in-memory cache with Redis and Kafka-based distributed sync

### Integration Modules (TIER-2)

- **adhar-kit-health** - Health checks (liveness, readiness) with Redis, Kafka, MongoDB, Elasticsearch, gRPC indicators
- **adhar-kit-test-commons** - TestContainers 1.21 helpers for Postgres, MySQL, MongoDB, Kafka, RabbitMQ, Vault
- **adhar-kit-messaging** - Kafka and RabbitMQ messaging with CloudEvents support
- **adhar-kit-docs** - OpenAPI 3.0 documentation with SpringDoc 2.8.6, global headers, security schemes
- **adhar-kit-grpc** - gRPC 1.73 with Protobuf 4.29, auto-service discovery, lifecycle management
- **adhar-kit-graphql** - GraphQL with schema registry, Relay cursor pagination, query complexity limits, DataLoader, security interceptor

### Enterprise Modules (TIER-3)

- **adhar-kit-persistence** - JPA with auditing, multi-tenancy (schema/discriminator/database), soft delete, SpecificationBuilder, transactional outbox, PersistenceMetricsCollector, pagination, bulk operations
- **adhar-kit-security** - OAuth2/OIDC, JWT with JJWT 0.12.6, CORS, CSRF, rate limiting, security audit logging
- **adhar-kit-config** - Spring Cloud Config, Vault, Jasypt encryption, dynamic refresh
- **adhar-kit-ai** - Spring AI with OpenAI, Azure OpenAI, Ollama; chat, embeddings, RAG, image generation, function calling
- **adhar-kit-analytics** - PostHog integration, event tracking, feature flags, CloudEvent publishing
- **adhar-kit-kubernetes** - Fabric8 7.3 client for ConfigMaps, Secrets, deployment scaling, pod listing, service discovery
- **adhar-kit-dapr** - Dapr SDK 1.14 for state, pub/sub, service invocation, bindings, actors, secrets, configuration
- **adhar-kit-batch** - Spring Batch 6 with job scheduling, CSV/JPA readers/writers, BatchMetrics, range partitioning
- **adhar-kit-notification** - Multi-channel (email, webhook, in-app, SMS), templates, retry with backoff, notification history
- **adhar-kit-event-sourcing** - Event store (JPA/in-memory), AggregateRoot, domain events, EventBus, CloudEvent envelopes
- **adhar-kit-perf-profiler** - @Profiled annotation, ProfilingRegistry, MemoryProfiler, Actuator endpoint, hotspot detection
- **adhar-kit-rewrite** - OpenRewrite 8.78 with 22 recipe sets for Java, Spring Boot, Quarkus, Micronaut, Jakarta EE, cross-framework migration
- **adhar-kit-starter** - Unified AdharFacade with all 28 module accessors and convenience shortcuts

### Build Infrastructure

- **adhar-kit-bom** - Bill of Materials for consistent dependency management
- **adhar-kit-parent** - Parent POM with JaCoCo 80% coverage enforcement, Maven Enforcer (Java 25+, Maven 3.8+)
- **adhar-kit-maven-plugin** - Release management, changelog generation, code generation (DTO, Controller, Repository)

### Dependencies

| Library | Version |
|---------|---------|
| Spring Boot | 4.1.0 |
| Spring Cloud | 2025.0.0 |
| OpenTelemetry | 1.51.0 |
| Resilience4j | 2.3.0 |
| Micrometer | 1.15.0 |
| Flyway | 11.8.2 |
| gRPC | 1.73.0 |
| Fabric8 K8s Client | 7.3.1 |
| Dapr SDK | 1.14.1 |
| Spring AI | 1.0.0-SNAPSHOT |
| OpenRewrite | 8.78.1 |
| TestContainers | 1.21.3 |
| Mockito | 5.18.0 |

[Unreleased]: https://github.com/adhar-io/adhar-kit/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/adhar-io/adhar-kit/releases/tag/v1.0.0
