package com.adhar.kit.temporal.durable;

/**
 * A {@code DurableRun}'s {@code status}, as the namespace's interpreter writes it.
 *
 * @param phase             {@code Pending} (or empty, not yet seen), {@code Accepted}, {@code Refused}, {@code Done}
 * @param reason            e.g. {@code DefinitionChanged}, {@code NotDeclared}, {@code InvalidRequest}; for Done the outcome
 * @param message           the interpreter's explanation
 * @param workflowId        the Temporal workflow id, once accepted
 * @param runId             the Temporal run id, once accepted
 * @param temporalNamespace {@code <ns>.adhar} for a canvas run
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public record DurableRunStatus(String phase, String reason, String message, String workflowId, String runId,
                               String temporalNamespace) {

    /** @return true once the interpreter has decided: accepted, refused or done */
    public boolean decided() {
        return "Accepted".equals(phase) || "Refused".equals(phase) || "Done".equals(phase);
    }

    /** @return true when the interpreter refused the request */
    public boolean refused() {
        return "Refused".equals(phase);
    }
}
