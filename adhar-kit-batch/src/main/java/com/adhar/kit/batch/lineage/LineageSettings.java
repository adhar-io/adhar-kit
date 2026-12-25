package com.adhar.kit.batch.lineage;

import java.net.URI;
import java.util.function.Function;

/**
 * Where a run's lineage goes, from the OpenLineage client's own variables, which the
 * {@code BatchJob} composition sets when {@code lineage.enabled} (design 0025 §5.11, D11), and
 * the names the run's job takes there.
 *
 * <pre>
 * OPENLINEAGE_URL        the receiver; lineage is on when it is set
 * OPENLINEAGE_ENDPOINT   the path under it; unset, the client's default /api/v1/lineage
 * OPENLINEAGE_NAMESPACE  the job's namespace; unset, "default"
 * OPENLINEAGE_API_KEY    sent as "Authorization: Bearer &lt;key&gt;" when set
 * ADHAR_BATCH_NAME       the BatchJob: the job is named &lt;ADHAR_BATCH_NAME&gt;.&lt;job&gt;
 * </pre>
 *
 * @param url       {@code OPENLINEAGE_URL}
 * @param endpoint  {@code OPENLINEAGE_ENDPOINT}, {@code null} when unset
 * @param namespace the job namespace
 * @param apiKey    {@code OPENLINEAGE_API_KEY}, {@code null} when unset
 * @param batchName the {@code BatchJob} ({@code ADHAR_BATCH_NAME}, else {@code spring.application.name}),
 *                  {@code null} when neither is set
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public record LineageSettings(String url, String endpoint, String namespace, String apiKey, String batchName) {

    /** The receiver. */
    public static final String URL = "OPENLINEAGE_URL";
    /** The path under it. */
    public static final String ENDPOINT = "OPENLINEAGE_ENDPOINT";
    /** The job namespace. */
    public static final String NAMESPACE = "OPENLINEAGE_NAMESPACE";
    /** The receiver's token. */
    public static final String API_KEY = "OPENLINEAGE_API_KEY";
    /** The client's own default path. */
    static final String DEFAULT_ENDPOINT = "/api/v1/lineage";
    /** The namespace when none is set: the OpenLineage client's own default. */
    static final String DEFAULT_NAMESPACE = "default";

    /**
     * @param env reads a variable or property by its exact name ({@code null} when unset)
     * @return the settings
     */
    public static LineageSettings from(Function<String, String> env) {
        String namespace = trim(env.apply(NAMESPACE));
        String batch = trim(env.apply("ADHAR_BATCH_NAME"));
        return new LineageSettings(trim(env.apply(URL)), trim(env.apply(ENDPOINT)),
                namespace == null ? DEFAULT_NAMESPACE : namespace, trim(env.apply(API_KEY)),
                batch != null ? batch : trim(env.apply("spring.application.name")));
    }

    /**
     * @param jobName the Spring Batch job ({@code ADHAR_BATCH_JOB} on the platform)
     * @return the OpenLineage job name: {@code <ADHAR_BATCH_NAME>.<job>}, or the job alone when
     *         the run belongs to no {@code BatchJob}
     */
    public String jobName(String jobName) {
        return batchName == null ? jobName : batchName + "." + jobName;
    }

    /**
     * The one address events are POSTed to: the URL with the endpoint under it. The client refuses
     * a URL with a path and an endpoint; a receiver behind a path prefix is common, so the kit
     * joins them itself.
     *
     * @return the receiver's address
     */
    public URI target() {
        URI base = URI.create(url);
        String path = base.getPath() == null ? "" : base.getPath();
        String rest = endpoint != null ? endpoint : (path.isEmpty() || "/".equals(path) ? DEFAULT_ENDPOINT : "");
        String joined = (path.endsWith("/") ? path.substring(0, path.length() - 1) : path)
                + (rest.isEmpty() || rest.startsWith("/") ? rest : "/" + rest);
        return base.resolve(joined.isEmpty() ? "/" : joined);
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
