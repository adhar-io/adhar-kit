package com.adhar.kit.it.micronaut;

import com.adhar.kit.starter.AdharFacade;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

/**
 * A controller with the facade injected; micronaut-openapi documents it at compile time into
 * {@code META-INF/swagger/orders-service-1.4.yml}.
 */
@OpenAPIDefinition(info = @Info(title = "orders-service", version = "1.4"))
@Controller("/orders")
public class OrderController {

    private final AdharFacade adhar;

    public OrderController(AdharFacade adhar) {
        this.adhar = adhar;
    }

    @Get("/{id}")
    public String place(@PathVariable String id) {
        return adhar.traced("micronaut.place-order", () -> "placed " + id);
    }
}
