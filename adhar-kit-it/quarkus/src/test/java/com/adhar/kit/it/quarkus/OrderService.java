package com.adhar.kit.it.quarkus;

import com.adhar.kit.starter.AdharFacade;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/** An application bean that has the facade injected, as a Quarkus service would. */
@ApplicationScoped
public class OrderService {

    @Inject
    AdharFacade adhar;

    public String place(String id) {
        return adhar.traced("quarkus.place-order", () -> "placed " + id);
    }

    public AdharFacade adhar() {
        return adhar;
    }
}
