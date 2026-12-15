package com.adhar.kit.temporal.durable;

/**
 * A created {@code DurableRun} (workflows.adhar.io/v1alpha1).
 *
 * @param namespace  its namespace (the interpreter's: the service's own environment namespace)
 * @param name       its name
 * @param uid        its uid; the interpreter's workflow id is {@code <definition>-<sha256(uid)[:8]>}
 * @param definition the DurableWorkflow it starts
 * @param specHash   the definition's spec hash it was created against
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public record DurableRunRef(String namespace, String name, String uid, String definition, String specHash) {
}
