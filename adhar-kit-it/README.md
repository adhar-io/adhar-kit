# adhar-kit-it — runtime integration tests

Never published. Each module is one application: `adhar-kit-starter` plus ONE runtime, with the
classpath a service on that runtime really has (the starter's Spring Boot jars included). The
tests start the runtime and check the same contract, `FacadeContract` in `support/`: the facade the
runtime hands over is the singleton, `currentFramework()` names the runtime, metrics land in the
application's registry, `traced` produces a span (in-memory OpenTelemetry exporter), `resilient`
opens a circuit, health reports, logging/cache/config/utilities work, and a module switched off in
the runtime's own configuration is refused.

| Module | Runtime started | Facade from | Also checks |
|--------|-----------------|-------------|-------------|
| `plain` | none (`main`) | `AdharFacade.getInstance()` | Spring/Vert.x jars alone are `OTHER` |
| `quarkus` | `@QuarkusTest` (ArC, quarkus-rest) | `@Inject` (`CdiAdharFacadeProducer`) | `/q/openapi` carries `AdharOasFilter`'s settings |
| `micronaut` | `ApplicationContext` | `getBean` (`MicronautAdharFacadeFactory`) | the micronaut-openapi document merged by `MicronautOpenApiIntegration` |
| `helidon-se` | `WebServer` on a free port | `HelidonSeBootstrap.adhar()` | requests through the server traced and timed |
| `helidon-mp` | Helidon's CDI container + MP server | `@Inject` (`CdiAdharFacadeProducer`) | `/openapi` carries `AdharOasFilter`'s settings |
| `vertx` | `Vertx.vertx()` + a verticle | `VertxAdharFacadeBootstrap.from(vertx)` | a Vert.x context thread is `VERTX` before anything declares |

Built by a plain `./mvnw verify` through the root pom's default-active `runtime-it` profile;
naming another profile (`-Prelease`) leaves it out. One runtime:

```bash
./mvnw -pl adhar-kit-it/quarkus -am verify
```

Each module imports the BOMs that decide the versions of the starter's own dependencies in a real
service on that runtime: `quarkus-bom` ahead of Spring Boot's for Quarkus (Spring Boot's Jandex
3.3 fails the Quarkus 4 build), Spring Boot's then `micronaut-platform` for Micronaut, and
`helidon-dependencies` for Helidon MP (Spring Boot's Jersey 4 stops the MP server; Helidon needs
Jersey 3.1 and `jakarta.annotation-api` 2.1).
