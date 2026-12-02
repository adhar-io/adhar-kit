package com.adhar.kit.starter.helidon;

import com.adhar.kit.starter.AdharFacade;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Reserve;
import jakarta.inject.Singleton;

/**
 * Helidon MP CDI producer for {@link AdharFacade}.
 *
 * <p>Helidon MP runs on Weld, so the same CDI producer pattern that works for
 * Quarkus also works here. For Helidon SE (no DI container), see
 * {@link HelidonSeBootstrap}.</p>
 *
 * <pre>{@code
 * @Path("/orders")
 * public class OrderResource {
 *     @Inject AdharFacade adhar;
 * }
 * }</pre>
 *
 * <p><b>Why {@code @Reserve}:</b> this jar also ships
 * {@link com.adhar.kit.starter.quarkus.QuarkusAdharFacadeProducer}, an identical
 * producer, and both sit in the same {@code beans.xml} archive. Quarkus ArC
 * discovers both, which made every {@code @Inject AdharFacade} fail with
 * {@code AmbiguousResolutionException}. A CDI 5 reserve ({@code @Priority} selects
 * it) yields to any non-reserve {@code AdharFacade} bean, so under Quarkus 4 the
 * Quarkus producer wins. On CDI 4.x containers the {@code Reserve} annotation
 * type is absent at runtime, the JVM drops it, and this producer behaves exactly
 * as before.</p>
 */
@Singleton
public class HelidonAdharFacadeProducer {

    @Produces
    @ApplicationScoped
    @Reserve
    @Priority(0)
    public AdharFacade adharFacade() {
        return AdharFacade.getInstance();
    }
}
