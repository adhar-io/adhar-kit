package com.adhar.kit.batch.scheduler.quartz;

import org.junit.jupiter.api.DisplayName;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * AQ.1 on the {@code simple} engine; the case itself is {@link OncePerSlotContract}.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("AQ.1 once per slot, simple engine")
class OncePerSlotSimpleTestContainerTest extends OncePerSlotContract {

    @Override
    String engine() {
        return "simple";
    }
}
