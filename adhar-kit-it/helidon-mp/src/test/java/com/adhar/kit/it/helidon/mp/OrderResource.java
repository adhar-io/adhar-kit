package com.adhar.kit.it.helidon.mp;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;

/** A JAX-RS resource using the injected facade. */
@Path("/orders")
@RequestScoped
public class OrderResource {

    @Inject
    OrderService orders;

    @GET
    @Path("/{id}")
    public String place(@PathParam("id") String id) {
        return orders.place(id);
    }
}
