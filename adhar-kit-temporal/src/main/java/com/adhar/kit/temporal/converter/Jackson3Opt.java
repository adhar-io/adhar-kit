package com.adhar.kit.temporal.converter;

import io.temporal.common.converter.JacksonJsonPayloadConverter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;

/**
 * {@code adhar.temporal.jackson3=true}: the SDK's default JSON payload converter delegates to Jackson 3
 * with Jackson 2's wire defaults ({@code JacksonJsonPayloadConverter.setDefaultAsJackson3(true, true)},
 * experimental in 1.41). It is global to the JVM, and the auto-configuration applies it while the context
 * starts, before the starter starts the workers on ApplicationReadyEvent. Off by default: a history recorded with one
 * converter must replay with the same one, so turn it on for a new service, or after a replay test over
 * recorded histories passes with it.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Slf4j
public class Jackson3Opt implements InitializingBean {

    @Override
    public void afterPropertiesSet() {
        JacksonJsonPayloadConverter.setDefaultAsJackson3(true, true);
        log.info("Temporal: the default JSON payload converter uses Jackson 3 (Jackson 2 wire defaults)");
    }
}
