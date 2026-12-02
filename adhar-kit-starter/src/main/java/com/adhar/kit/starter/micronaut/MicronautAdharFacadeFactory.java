package com.adhar.kit.starter.micronaut;

import com.adhar.kit.starter.AdharFacade;
import io.micronaut.context.annotation.Factory;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Reserve;
import jakarta.inject.Singleton;

/**
 * Micronaut factory for {@link AdharFacade}.
 *
 * <p>Exposes the facade as a singleton bean for compile-time DI. Inject it the
 * same way as any Micronaut bean:</p>
 *
 * <pre>{@code
 * @Controller("/orders")
 * public class OrderController {
 *     @Inject AdharFacade adhar;
 * }
 * }</pre>
 *
 * <p><b>Why {@code @Reserve}:</b> Quarkus ArC treats a method carrying a scope
 * annotation (here {@code jakarta.inject.Singleton}) as a producer even without
 * {@code @Produces}, so under Quarkus this method competed with
 * {@link com.adhar.kit.starter.quarkus.QuarkusAdharFacadeProducer} and every
 * {@code @Inject AdharFacade} failed as ambiguous. As a CDI 5 reserve it yields
 * to the Quarkus producer. Micronaut does not interpret these CDI annotations.</p>
 */
@Factory
public class MicronautAdharFacadeFactory {

    @Singleton
    @Reserve
    @Priority(0)
    public AdharFacade adharFacade() {
        return AdharFacade.getInstance();
    }
}
