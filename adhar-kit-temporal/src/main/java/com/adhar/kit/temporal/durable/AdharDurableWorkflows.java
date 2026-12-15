package com.adhar.kit.temporal.durable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Starts the platform's canvas workflows from code (design 0029 §7.10, T5-K1): a service creates a
 * {@code DurableRun} (workflows.adhar.io/v1alpha1) in its own namespace, as its own ServiceAccount, and the
 * namespace's interpreter starts the run. Provenance is {@code serviceaccount}.
 *
 * <p>{@link #start(String, Map)} reads the {@code DurableWorkflow}, takes its spec hash (the interpreter's
 * own function, {@link CanonicalJson#specHash}), asks the API server who the service is
 * ({@code SelfSubjectReview}) and creates the request with that {@code spec.actor}: the platform's P5 policy
 * refuses a request whose actor is not exactly the caller. The ServiceAccount needs, in its namespace,
 * {@code get} on {@code durableworkflows} and {@code create} (and, to read the outcome, {@code get}) on
 * {@code durableruns}; the templates ship that Role commented out in {@code deploy/base/rbac.yaml}.</p>
 *
 * <pre>{@code
 * DurableRunRef run = durable.start("release-check", Map.of("version", "1.4.2"));
 * DurableRunStatus status = durable.awaitDecision(run, Duration.ofSeconds(30));
 * }</pre>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class AdharDurableWorkflows {

    static final String GROUP_PATH = "/apis/workflows.adhar.io/v1alpha1/namespaces/";
    static final String SELF_SUBJECT_REVIEW = "/apis/authentication.k8s.io/v1/selfsubjectreviews";

    /** The DurableRun CRD's limits on {@code spec.parameters}. */
    public static final int MAX_PARAMETERS = 64;
    /** The longest parameter value the CRD admits. */
    public static final int MAX_PARAMETER_LENGTH = 8192;

    private static final Pattern NAME = Pattern.compile("[a-z0-9]([-a-z0-9.]*[a-z0-9])?");
    private static final int GENERATE_NAME_PREFIX = 57;

    private final KubernetesApi api;
    private final String namespace;
    private final Clock clock;
    private final Duration pollInterval;

    /**
     * @param api          the Kubernetes API as the pod's ServiceAccount, or null outside a cluster
     * @param namespace    the namespace of the definitions (the pod's own), or null outside a cluster
     * @param clock        for {@link #awaitDecision}
     * @param pollInterval how often {@link #awaitDecision} reads the request
     */
    public AdharDurableWorkflows(KubernetesApi api, String namespace, Clock clock, Duration pollInterval) {
        this.api = api;
        this.namespace = namespace;
        this.clock = clock;
        this.pollInterval = pollInterval;
    }

    /**
     * Starts a canvas definition, with a generated request name.
     *
     * @param definition the DurableWorkflow's name, in this service's namespace
     * @param parameters the run's parameters (strings, as on the canvas form)
     * @return the created request
     * @throws DurableWorkflowsException the definition does not exist, a grant is missing, or the parameters
     *                                   break the CRD's limits
     */
    public DurableRunRef start(String definition, Map<String, String> parameters) {
        return start(definition, parameters, null);
    }

    /**
     * Starts a canvas definition under a request name the caller chooses, so that retrying the call never
     * starts a second run: a request of that name that already names the same definition is returned as is.
     *
     * @param definition  the DurableWorkflow's name, in this service's namespace
     * @param parameters  the run's parameters
     * @param requestName the DurableRun's name, or null to generate one
     * @return the created (or already existing) request
     * @throws DurableWorkflowsException as {@link #start(String, Map)}, or when {@code requestName} is taken
     *                                   by a request for another definition
     */
    public DurableRunRef start(String definition, Map<String, String> parameters, String requestName) {
        String ns = namespace();
        requireName("definition", definition);
        if (requestName != null) {
            requireName("requestName", requestName);
        }
        Map<String, String> params = checkParameters(parameters);

        KubernetesApi.Response def = api().get(GROUP_PATH + ns + "/durableworkflows/" + encode(definition));
        if (def.status() == 404) {
            throw new DurableWorkflowsException("DurableWorkflow " + ns + "/" + definition + " does not exist");
        }
        requireOk(def, "get durableworkflows " + ns + "/" + definition);
        String specHash = CanonicalJson.specHash(def.body().path("spec"));

        KubernetesApi.Response who = api().post(SELF_SUBJECT_REVIEW, KubernetesApi.JSON.createObjectNode()
                .put("apiVersion", "authentication.k8s.io/v1").put("kind", "SelfSubjectReview"));
        requireOk(who, "create selfsubjectreviews");
        JsonNode user = who.body().path("status").path("userInfo");
        String username = user.path("username").asText("");
        if (username.isEmpty()) {
            throw new DurableWorkflowsException("the API server's SelfSubjectReview named no user");
        }

        ObjectNode run = KubernetesApi.JSON.createObjectNode()
                .put("apiVersion", "workflows.adhar.io/v1alpha1").put("kind", "DurableRun");
        ObjectNode metadata = run.putObject("metadata");
        if (requestName != null) {
            metadata.put("name", requestName);
        } else {
            metadata.put("generateName", prefix(definition));
        }
        metadata.putObject("labels").put("app.kubernetes.io/managed-by", "adhar-kit-temporal");
        ObjectNode spec = run.putObject("spec");
        ObjectNode actor = spec.putObject("actor").put("username", username);
        ArrayNode groups = actor.putArray("groups");
        user.path("groups").forEach(g -> groups.add(g.asText()));
        spec.putObject("definition").put("name", definition).put("specHash", specHash);
        if (!params.isEmpty()) {
            ObjectNode p = spec.putObject("parameters");
            params.forEach(p::put);
        }

        KubernetesApi.Response created = api().post(GROUP_PATH + ns + "/durableruns", run);
        if (created.status() == 409 && requestName != null) {
            return existing(ns, requestName, definition);
        }
        requireOk(created, "create durableruns in " + ns);
        return ref(ns, created.body());
    }

    /**
     * @param run a created request
     * @return its status as the interpreter last wrote it
     */
    public DurableRunStatus status(DurableRunRef run) {
        KubernetesApi.Response r = api().get(GROUP_PATH + run.namespace() + "/durableruns/" + encode(run.name()));
        if (r.status() == 404) {
            throw new DurableWorkflowsException("DurableRun " + run.namespace() + "/" + run.name()
                    + " does not exist (requests settled more than a week ago are deleted)");
        }
        requireOk(r, "get durableruns " + run.namespace() + "/" + run.name());
        JsonNode s = r.body().path("status");
        return new DurableRunStatus(s.path("phase").asText(""), s.path("reason").asText(""), s.path("message").asText(""),
                s.path("workflowId").asText(""), s.path("runId").asText(""), s.path("temporalNamespace").asText(""));
    }

    /**
     * Waits until the interpreter has accepted, refused or finished the request.
     *
     * @param run     a created request
     * @param timeout how long to wait
     * @return the decided status, or the last status read when the timeout passed first
     */
    public DurableRunStatus awaitDecision(DurableRunRef run, Duration timeout) {
        Instant deadline = clock.instant().plus(timeout);
        DurableRunStatus status = status(run);
        while (!status.decided() && clock.instant().isBefore(deadline)) {
            try {
                Thread.sleep(pollInterval.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return status;
            }
            status = status(run);
        }
        return status;
    }

    private DurableRunRef existing(String ns, String requestName, String definition) {
        KubernetesApi.Response r = api().get(GROUP_PATH + ns + "/durableruns/" + encode(requestName));
        requireOk(r, "get durableruns " + ns + "/" + requestName);
        String named = r.body().path("spec").path("definition").path("name").asText("");
        if (!definition.equals(named)) {
            throw new DurableWorkflowsException("DurableRun " + ns + "/" + requestName + " already exists for definition '"
                    + named + "', not '" + definition + "'");
        }
        return ref(ns, r.body());
    }

    private static DurableRunRef ref(String ns, JsonNode object) {
        JsonNode m = object.path("metadata");
        JsonNode d = object.path("spec").path("definition");
        return new DurableRunRef(m.path("namespace").asText(ns), m.path("name").asText(), m.path("uid").asText(),
                d.path("name").asText(), d.path("specHash").asText());
    }

    static Map<String, String> checkParameters(Map<String, String> parameters) {
        Map<String, String> params = new LinkedHashMap<>(parameters == null ? Map.of() : parameters);
        if (params.size() > MAX_PARAMETERS) {
            throw new DurableWorkflowsException("a DurableRun takes at most " + MAX_PARAMETERS + " parameters, not " + params.size());
        }
        params.forEach((k, v) -> {
            if (k == null || k.isBlank()) {
                throw new DurableWorkflowsException("a parameter has no name");
            }
            Objects.requireNonNull(v, () -> "parameter " + k + " has no value");
            if (v.length() > MAX_PARAMETER_LENGTH) {
                throw new DurableWorkflowsException("parameter " + k + " is " + v.length() + " characters; the limit is " + MAX_PARAMETER_LENGTH);
            }
        });
        return params;
    }

    static String prefix(String definition) {
        String p = definition.length() > GENERATE_NAME_PREFIX ? definition.substring(0, GENERATE_NAME_PREFIX) : definition;
        return p.replaceAll("[-.]+$", "") + "-";
    }

    private static void requireName(String what, String name) {
        if (name == null || name.length() > 253 || !NAME.matcher(name).matches()) {
            throw new DurableWorkflowsException(what + " '" + name + "' is not a Kubernetes object name");
        }
    }

    private static void requireOk(KubernetesApi.Response r, String call) {
        if (r.status() == 403) {
            throw new DurableWorkflowsException("this service's ServiceAccount may not " + call + ": grant it in a Role"
                    + " (see deploy/base/rbac.yaml) - " + r.message());
        }
        if (r.status() == 422 || r.status() == 400) {
            throw new DurableWorkflowsException("the API server refused " + call + ": " + r.message());
        }
        if (r.status() / 100 != 2) {
            throw new DurableWorkflowsException(call + " failed: " + r.message());
        }
    }

    private KubernetesApi api() {
        if (api == null) {
            throw new DurableWorkflowsException("no Kubernetes API: not running in a pod, or the pod mounts no ServiceAccount"
                    + " token (automountServiceAccountToken: false); a DurableRun is created with the pod's ServiceAccount");
        }
        return api;
    }

    private String namespace() {
        if (namespace == null || namespace.isBlank()) {
            throw new DurableWorkflowsException("the pod's namespace is unknown (no ServiceAccount namespace file, no POD_NAMESPACE)");
        }
        return namespace;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
