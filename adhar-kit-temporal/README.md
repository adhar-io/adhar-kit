# Adhar Kit Temporal

> A Temporal worker or client on the Adhar platform: the connection the `DurableWorker`
> composition hands the pod, a Keycloak token on every call, workers that drain on SIGTERM, and
> durable runs requested as the service itself.

Design: `adhar/docs/design/0029-temporal-durable-workflows.md` (§10.2 the kit module, §7.10 the
`DurableWorker`, §14 T4-K1 and T5-K1). The platform runs Temporal in `adhar-system` and composes
one `DurableWorker` per service; this module is the code inside that service's pod.

## Pins

| Artifact | Version | Released | Note |
|---|---|---|---|
| `io.temporal:temporal-bom` (imported by `adhar-kit-bom`) | 1.42.0 | | Manages `io.temporal:*` only. The design and the platform's server (1.32.2) were proven live with 1.41.1; 1.42.0 is proven by this module's tests on the SDK's in-process test server only. |
| gRPC (`io.grpc:*`) | 1.84.1 | managed by Spring Boot 4.2.0 | Boot's BOM is imported before the kit's `grpc-bom` 1.86.0, so Boot's wins. |
| `com.google.protobuf:protobuf-java` | 4.36.2 | managed by Spring Boot 4.2.0 | |

V-19 / V-20 (does the SDK run on what Boot 4.2 resolves?): yes. `AdharTemporalWorkerContextTest`
starts a full Spring context on gRPC 1.84.1 and protobuf 4.36.2, polls a task queue on the
SDK's in-process test server and completes a workflow and an activity end to end.

## What it provides

| Area | Classes |
|---|---|
| The platform's connection | `TemporalEnvironmentPostProcessor` (maps `ADHAR_TEMPORAL_*` onto `spring.temporal.*` and `adhar.temporal.*`), `AdharTemporalProperties` |
| Authentication and TLS | `AdharTemporalAuthPlugin` (a `WorkflowServiceStubsPlugin`: platform CA, server name, bearer token), `ClientCredentialsSupplier` (Keycloak client-credentials, cached to the token's own expiry) |
| Search attributes | `AdharSearchAttributesInterceptor` stamps `AdharApplication` / `AdharEnvironment` on every start, signal-with-start and update-with-start |
| Lifecycle | `GracefulWorkerShutdown` (stop polling, then let running tasks finish within `adhar.temporal.shutdown-timeout`) |
| Readiness | `TemporalWorkerHealthIndicator` (bean `temporal`) |
| Metrics | `TemporalMeterTags` adds `application`, `environment` and `temporal_namespace` to every `temporal_*` meter |
| Payloads | `adhar.temporal.jackson3=true` switches the SDK's JSON converter to Jackson 3 (opt-in) |
| Durable workflows | `AdharDurableWorkflows` (`start`, `status`, `awaitDecision`), `DurableRunRef`, `DurableRunStatus`, `CanonicalJson` |

Everything else is Temporal's own `temporal-spring-boot-starter`, which this module depends on:
workers, `@WorkflowImpl` / `@ActivityImpl` auto-discovery, the `WorkflowClient`, Micrometer
metrics and the OpenTracing shim over the application's OpenTelemetry bean all come from the
starter. The kit configures the starter; it does not replace it.

## Installation

```xml
<dependency>
    <groupId>com.adhar.kit</groupId>
    <artifactId>adhar-kit-temporal</artifactId>
</dependency>
```

The version comes from `adhar-kit-bom`. The module is not part of `adhar-kit-starter`, because
it brings gRPC and the Temporal SDK with it. A service that wants it says so.

## The environment the platform provides

The `DurableWorker` composition writes ConfigMap `<name>-temporal` and the deployment reads it
with `envFrom`. Each variable maps onto a property at the LOWEST precedence, so anything the
application sets itself wins:

| Variable | Property |
|---|---|
| `ADHAR_TEMPORAL_ADDRESS` | `spring.temporal.connection.target` |
| `ADHAR_TEMPORAL_NAMESPACE` | `spring.temporal.namespace` |
| `ADHAR_TEMPORAL_TASK_QUEUE` | `adhar.temporal.task-queue` and, for a worker with no `spring.temporal.workers` / `workers-auto-discovery` of its own, `spring.temporal.workers[0].task-queue` |
| `ADHAR_TEMPORAL_MODE` | `adhar.temporal.mode` (`worker` or `client`); `client` also sets `spring.temporal.start-workers=false` |
| `ADHAR_TEMPORAL_TLS` | `adhar.temporal.tls.enabled` and `spring.temporal.connection.enable-https` |
| `ADHAR_TEMPORAL_TLS_SERVER_NAME` | `adhar.temporal.tls.server-name` |
| `ADHAR_TEMPORAL_CA_FILE` | `adhar.temporal.tls.ca-file` |
| `ADHAR_TEMPORAL_OIDC_ISSUER` | `adhar.temporal.oidc.issuer` |
| `ADHAR_TEMPORAL_OIDC_TOKEN_URL` | `adhar.temporal.oidc.token-url` |
| `ADHAR_TEMPORAL_OIDC_CLIENT_ID` | `adhar.temporal.oidc.client-id` |
| `ADHAR_TEMPORAL_OIDC_CLIENT_SECRET_FILE` | `adhar.temporal.oidc.client-secret-file` |
| `ADHAR_TEMPORAL_OIDC_CLIENT_ASSERTION_FILE` | `adhar.temporal.oidc.client-assertion-file` |

`spring.temporal.connection.enable-https` is always set explicitly, to `false` unless TLS is on.
Temporal's starter switches HTTPS ON by itself when an API key is present and HTTPS is unset, so
leaving it unset would make a bearer token enable TLS against a laptop dev server
(`AdharTemporalAuthPluginTest.httpsIsNeverSwitchedOnByTheTokenAlone`).

On a laptop none of these variables exist, and the application's defaults apply:

```properties
spring.temporal.connection.target=${ADHAR_TEMPORAL_ADDRESS:localhost:7233}
spring.temporal.namespace=${ADHAR_TEMPORAL_NAMESPACE:default}
adhar.temporal.task-queue=${ADHAR_TEMPORAL_TASK_QUEUE:my-service}
spring.temporal.workers-auto-discovery.packages=com.example.myservice
```

## A connection the kit refuses

The start fails, with every problem named in one message, when the configuration would connect
in a way the platform never should:

- a worker with no task queue;
- a namespace ending in `.adhar` (the platform's own namespaces);
- OIDC half configured (an issuer or token URL, then a client id with its secret file and/or a
  ServiceAccount assertion file; half a secret client is refused even beside an assertion);
- OIDC without TLS (a bearer token in clear text);
- TLS without a CA file (the frontend could not be verified);
- a negative `adhar.temporal.shutdown-timeout`.

## Tokens

`ClientCredentialsSupplier` asks Keycloak for a client-credentials token and keeps it until
`refresh-before-expiry` (default 60 s) before the `exp` IN THE TOKEN, measured on the wall clock.
The secret file is re-read on every refresh, so a rotated secret is used without a restart. When
Keycloak cannot be reached the still-valid token keeps being served; once it has expired the call
fails with the token endpoint's status and error, and never with the secret.

With `client-assertion-file` set (the `DurableWorker` composition publishes
`/var/run/secrets/adhar/keycloak/token`), the worker authenticates with its Kubernetes
ServiceAccount token instead (design 0029 T6-15): a projected token whose audience is the realm,
sent as a jwt-bearer `client_assertion` with NO client id — Keycloak finds the client
`temporal-w-<ns>.<worker>` by the token's issuer and subject — so there is no secret to hold or
rotate. It is tried first on every refresh and re-read each time (the kubelet renews it). While the
file is absent or Keycloak refuses it (the platform has not registered the ServiceAccount client
yet) the secret client is used, when one is configured; a failure of both carries the assertion's
refusal as a suppressed exception, and never either credential.

## Durable workflows from a service

`AdharDurableWorkflows` requests a run of a `DurableWorkflow` the same way a person does: it
creates a `DurableRun` (`workflows.adhar.io/v1alpha1`) in the pod's own namespace, AS THE
SERVICE ACCOUNT. The interpreter decides; the service observes the decision.

```java
DurableRunRef ref = durableWorkflows.start("db-migration-check", Map.of("target", "orders"));
DurableRunStatus decided = durableWorkflows.awaitDecision(ref, Duration.ofSeconds(30));
if (decided.refused()) {
    log.warn("refused: {} {}", decided.reason(), decided.message());
}
```

What it does, in order:

1. checks the definition name and the parameters (at most 64, each at most 8,192 characters)
   before any call;
2. reads the `DurableWorkflow` and computes its spec hash itself (`sha256:` over the canonical
   JSON of the spec, the same bytes the interpreter hashes; the shared vectors are in
   `src/test/resources/durable/spec-hash-v1.json`). The run therefore names the definition it
   was asked against, and the interpreter refuses it (`DefinitionChanged`) if the definition
   changed in between;
3. asks the API server who the service is (`SelfSubjectReview`) and copies that username and
   EXACTLY those groups into `spec.actor`, because the `adhar-durable-request-actor` policy
   admits a request only when the actor is the caller;
4. creates the request (a generated name, or the given one; a create that finds the given name
   already there returns that request only if it names the same definition).

The pod must mount its ServiceAccount token, and the ServiceAccount needs a Role (a
`SelfSubjectReview` needs none: every authenticated identity may ask who it is):

```yaml
rules:
  - apiGroups: ["workflows.adhar.io"]
    resources: ["durableworkflows"]
    verbs: ["get"]
  - apiGroups: ["workflows.adhar.io"]
    resources: ["durableruns"]
    verbs: ["create", "get"]
```

A 403 says exactly that, naming the call. Outside a pod, or in a pod with
`automountServiceAccountToken: false`, every call fails with "no Kubernetes API", naming both. A settled request is deleted by the platform
after a week; `status` of an older one says so.

## Properties

| Property | Default | Meaning |
|---|---|---|
| `adhar.temporal.enabled` | `true` | `false` turns off everything in this module, including the environment mapping |
| `adhar.temporal.task-queue` | | The worker's task queue |
| `adhar.temporal.mode` | `worker` | `client` starts no workers (a service that only starts or signals workflows) |
| `adhar.temporal.shutdown-timeout` | `45s` | How long running tasks get after polling stops; keep it under the pod's `terminationGracePeriodSeconds` |
| `adhar.temporal.jackson3` | `false` | Use the SDK's Jackson 3 converter. OFF by default: a converter change alters payloads, and a workflow replaying a history written by the other converter must still read it |
| `adhar.temporal.tls.enabled` | `false` | TLS to the frontend |
| `adhar.temporal.tls.server-name` | | The authority to verify (the frontend's in-cluster name) |
| `adhar.temporal.tls.ca-file` | | The platform CA bundle |
| `adhar.temporal.oidc.issuer` | | Keycloak realm URL; the token URL is derived from it when `token-url` is unset |
| `adhar.temporal.oidc.token-url` | | Explicit token endpoint |
| `adhar.temporal.oidc.client-id` | | |
| `adhar.temporal.oidc.client-secret-file` | | Re-read on every refresh |
| `adhar.temporal.oidc.client-assertion-file` | | Projected ServiceAccount token (audience = the realm); tried before the secret, re-read on every refresh |
| `adhar.temporal.oidc.refresh-before-expiry` | `60s` | |
| `adhar.temporal.search-attributes.enabled` | on when OIDC is configured | Stamp `AdharApplication` / `AdharEnvironment`; the platform's `TemporalNamespace` registers both, a laptop dev server does not |
| `adhar.temporal.search-attributes.application` | `spring.application.name` | |
| `adhar.temporal.search-attributes.environment` | `ADHAR_ENVIRONMENT`, then `POD_NAMESPACE`, then `local` | |

## Workflow code

Nothing in this module changes how workflow code is written. Two SDK facts worth knowing:

- `Workflow.getInfo().isContinueAsNewSuggested()` is the SDK's signal that a history is getting
  long; check it in a loop and `Workflow.continueAsNew(...)` when it is true (V-22).
- The SDK puts the workflow and activity ids in the logging MDC itself; the kit adds nothing there.

Worker versioning (`spring.temporal.workers[*].deployment-properties.*`: `deployment-name`,
`build-id`, `use-versioning`, `default-versioning-behavior`) is the starter's own configuration.
The kit does not map an environment variable onto it yet.

## Testing

`adhar-kit-test-commons` provides `@AdharTemporalTest` (the SDK's in-process test server, the
platform settings off) and `HistoryReplayer` (replay exported histories against the current
code). Both need `io.temporal:temporal-testing` on the test classpath.

## Deviations from design 0029 §10.2

- Traces use the starter's OpenTracing shim over the application's OpenTelemetry bean, not
  `temporal-opentelemetry`: the starter already installs the shim whenever the application has
  an OpenTelemetry bean, so the kit adds no second tracing interceptor.
- Common metric tags are a `MeterFilter` on `temporal_*` meters, not a custom metrics scope, so
  they reach meters the starter creates as well.
- Jackson 3 payloads are opt-in, for replay safety.
- Spring Boot is 4.2.0 (the design says 4.1), and gRPC / protobuf are the versions Boot manages.
