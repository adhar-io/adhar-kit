package com.adhar.kit.temporal.durable;

/**
 * A DurableRun could not be created or read: the definition does not exist, the ServiceAccount lacks a
 * grant, the parameters break the request's limits, or the API server could not be reached.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class DurableWorkflowsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param message what went wrong, naming the object and, for a refusal, the grant that is missing */
    public DurableWorkflowsException(String message) {
        super(message);
    }

    /**
     * @param message what went wrong
     * @param cause   the cause
     */
    public DurableWorkflowsException(String message, Throwable cause) {
        super(message, cause);
    }
}
