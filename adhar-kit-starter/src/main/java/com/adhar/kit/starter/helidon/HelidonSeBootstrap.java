package com.adhar.kit.starter.helidon;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.starter.AdharFacade;

/**
 * Helidon SE bootstrap for {@link AdharFacade}.
 *
 * <p>Helidon SE has no DI container, so call {@link #adhar()} once at startup and pass the result
 * around (or wire it into your own service registry). It declares {@link Framework#HELIDON} to
 * {@code FrameworkDetector}. Helidon MP gets the facade by injection from the starter's CDI
 * producer instead.</p>
 *
 * <pre>{@code
 * public static void main(String[] args) {
 *     AdharFacade adhar = HelidonSeBootstrap.adhar();
 *     WebServer.builder()
 *         .routing(r -> r.get("/health", (req, res) ->
 *             res.send(adhar.isHealthy() ? "UP" : "DOWN")))
 *         .build()
 *         .start();
 * }
 * }</pre>
 *
 * <p>Metrics go to Micrometer's global registry and spans to {@code GlobalOpenTelemetry} (Helidon's
 * OpenTelemetry tracer registers it as global by default); to use other instances call
 * {@link com.adhar.kit.starter.AdharFacadeBindings#bind} with them.</p>
 */
public final class HelidonSeBootstrap {

    private HelidonSeBootstrap() {}

    /**
     * Returns the singleton facade, initializing it on first call, and declares Helidon.
     *
     * @return the process-wide facade
     */
    public static AdharFacade adhar() {
        FrameworkDetector.declare(Framework.HELIDON);
        return AdharFacade.getInstance();
    }
}
