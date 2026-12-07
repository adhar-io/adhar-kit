package com.adhar.kit.batch.scheduler.quartz;

import org.junit.jupiter.api.DisplayName;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * AQ.1 on the {@code quartz} engine; the case itself is {@link OncePerSlotContract}.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("AQ.1 once per slot, quartz engine")
class OncePerSlotQuartzTestContainerTest extends OncePerSlotContract {

    @Override
    String engine() {
        return "quartz";
    }
}
