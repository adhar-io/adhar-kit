package com.adhar.kit.it.vertx;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.it.FacadeContract;
import com.adhar.kit.starter.AdharFacade;
import com.adhar.kit.starter.vertx.VertxAdharFacadeBootstrap;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.VerticleBase;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Vert.x application: {@code Vertx.vertx()}, a verticle that takes the facade from
 * {@link VertxAdharFacadeBootstrap#from(Vertx)} and uses it on the event loop.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class VertxRuntimeTest {

    private static final SimpleMeterRegistry REGISTRY = new SimpleMeterRegistry();
    private static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
    private static SdkTracerProvider tracerProvider;
    private static Vertx vertx;

    /** The verticle an application would write. */
    static final class OrderVerticle extends VerticleBase {
        final AtomicReference<AdharFacade> facade = new AtomicReference<>();

        @Override
        public Future<?> start() {
            AdharFacade adhar = VertxAdharFacadeBootstrap.from(vertx);
            facade.set(adhar);
            return vertx.eventBus().<String>consumer("orders", message ->
                    message.reply(adhar.traced("vertx.place-order", () -> "placed " + message.body())))
                    .completion();
        }
    }

    @BeforeAll
    static void startApplication() {
        FrameworkDetector.resetForTesting();
        System.setProperty("adhar.kit.modules.dapr", "false");
        Metrics.addRegistry(REGISTRY);
        tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(SPANS)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build());
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopApplication() throws Exception {
        await(vertx.close());
        System.clearProperty("adhar.kit.modules.dapr");
        Metrics.removeRegistry(REGISTRY);
        GlobalOpenTelemetry.resetForTest();
        tracerProvider.close();
        FrameworkDetector.resetForTesting();
    }

    private static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    @Test
    @Order(1)
    void codeRunningOnAVertxContextIsAVertxApplicationEvenBeforeAnythingDeclaresIt() throws Exception {
        assertThat(FrameworkDetector.declaredFramework()).isNull();
        assertThat(FrameworkDetector.detect()).as("off the event loop").isEqualTo(Framework.OTHER);

        Promise<Framework> onContext = Promise.promise();
        vertx.runOnContext(ignored -> onContext.complete(FrameworkDetector.detect()));
        assertThat(await(onContext.future())).as("on the event loop").isEqualTo(Framework.VERTX);
    }

    @Test
    @Order(2)
    void theVerticleGetsTheSingleFacadeAndTheBootstrapDeclaresVertx() throws Exception {
        OrderVerticle verticle = new OrderVerticle();
        await(vertx.deployVerticle(verticle));

        assertThat(verticle.facade.get()).isNotNull();
        assertThat(VertxAdharFacadeBootstrap.from(vertx)).isSameAs(verticle.facade.get());
        FacadeContract.assertRuntime(verticle.facade.get(), Framework.VERTX);

        String reply = await(vertx.eventBus().<String>request("orders", "42")).body();
        assertThat(reply).isEqualTo("placed 42");
        assertThat(SPANS.getFinishedSpanItems()).anyMatch(span -> span.getName().equals("vertx.place-order"));
        assertThat(REGISTRY.find("vertx.place-order").timer()).isNotNull();
    }

    @Test
    @Order(3)
    void everyCoreCapabilityWorks() {
        AdharFacade adhar = VertxAdharFacadeBootstrap.from(vertx);
        FacadeContract.assertMetricsRecordInto(adhar, REGISTRY);
        FacadeContract.assertTracedCreatesSpan(adhar, SPANS);
        FacadeContract.assertResilientOpensCircuit(adhar);
        FacadeContract.assertHealthReports(adhar);
        FacadeContract.assertEverydayModules(adhar);
        FacadeContract.assertModuleSwitchedOff("dapr", adhar::getDapr);
    }
}
