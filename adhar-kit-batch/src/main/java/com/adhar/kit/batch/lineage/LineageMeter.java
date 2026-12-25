package com.adhar.kit.batch.lineage;

/**
 * Counts each lineage event once by its result ({@code adhar.batch.lineage.events{result}}).
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@FunctionalInterface
public interface LineageMeter {

    /** Counts nothing (no meter registry). */
    LineageMeter NONE = result -> {
    };

    /**
     * @param result the event's result
     */
    void count(String result);
}
