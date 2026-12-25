package com.adhar.kit.commons.framework;

import lombok.extern.slf4j.Slf4j;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Predicate;

/**
 * Reports the framework the application is actually running on.
 *
 * <p>Class presence alone cannot answer that question: {@code adhar-kit-starter} puts Spring Boot
 * on every consumer's classpath (kit modules depend on Spring Boot starters), and the Kubernetes
 * client brings Vert.x along. A Quarkus service using the starter therefore contains
 * {@code org.springframework.boot.SpringApplication} and {@code io.vertx.core.Vertx}, and a plain
 * {@code main} contains both. Detection follows this rule instead, first match wins:</p>
 * <ol>
 *   <li><b>A running framework that declared itself.</b> The kit's integration point for each
 *       runtime calls {@link #declare(Framework)} when that runtime actually invokes it: Spring
 *       Boot when {@code SpringApplication} starts (a {@code SpringApplicationRunListener}
 *       registered by this module) and when the kit's auto-configuration runs; Quarkus and
 *       Helidon MP when their CDI container calls the starter's producer; Micronaut when its
 *       context calls the starter's factory; Helidon SE and Vert.x through their bootstrap
 *       helpers. A container framework replaces a Vert.x declaration (Vert.x runs inside Quarkus
 *       and next to Spring); otherwise the first declaration stays.</li>
 *   <li><b>A runtime the kit never brings transitively</b>, by class presence: Quarkus
 *       ({@code io.quarkus.runtime.Quarkus}), then Micronaut
 *       ({@code io.micronaut.context.ApplicationContext}), then Helidon
 *       ({@code io.helidon.webserver.WebServer} or {@code io.helidon.microprofile.cdi.Main}).
 *       Every kit module declares these frameworks {@code optional}, so their classes are there
 *       only when the application chose the framework.</li>
 *   <li><b>Vert.x</b> when the calling thread runs on a Vert.x context
 *       ({@code Vertx.currentContext() != null}); the class alone is no evidence.</li>
 *   <li>{@link Framework#OTHER}: plain Java. A Spring Boot class on the classpath does not make an
 *       application a Spring Boot application until Spring Boot starts.</li>
 * </ol>
 *
 * <p>Only a declaration is final. Until one arrives the answer is re-evaluated on each call (the
 * class lookups are cached, the Vert.x check is per thread), so a facade touched in a static
 * initializer before the framework starts does not freeze a guess.</p>
 *
 * @author Adhar Platform Team
 * @since 1.0.0
 */
@Slf4j
public final class FrameworkDetector {

    static final String QUARKUS_MARKER = "io.quarkus.runtime.Quarkus";
    static final String MICRONAUT_MARKER = "io.micronaut.context.ApplicationContext";
    static final String HELIDON_SE_MARKER = "io.helidon.webserver.WebServer";
    static final String HELIDON_MP_MARKER = "io.helidon.microprofile.cdi.Main";
    static final String VERTX_MARKER = "io.vertx.core.Vertx";

    private static volatile Framework declared;
    private static volatile Framework forced;
    private static volatile Framework lastReported;
    private static volatile ClasspathEvidence evidence;

    private FrameworkDetector() {}

    /**
     * Returns the running framework, following the rule in the class documentation.
     *
     * @return detected framework, never {@code null}
     */
    public static Framework detect() {
        Framework result = forced;
        if (result == null) {
            result = declared;
        }
        if (result == null) {
            result = evidence().infer();
        }
        if (result != lastReported) {
            lastReported = result;
            log.debug("Detected framework: {}", result);
        }
        return result;
    }

    /**
     * Records that {@code framework} is running this application. Called by the kit's integration
     * point for each runtime when that runtime invokes it; applications do not need to call it.
     *
     * <p>A container framework (Spring Boot, Quarkus, Micronaut, Helidon) replaces an earlier
     * Vert.x declaration; any other earlier declaration stays.</p>
     *
     * @param framework the framework that is running; {@code null} and {@link Framework#OTHER}
     *                  are ignored
     */
    public static void declare(Framework framework) {
        if (framework == null || framework == Framework.OTHER) {
            return;
        }
        synchronized (FrameworkDetector.class) {
            Framework current = declared;
            if (current == null || (current == Framework.VERTX && framework != Framework.VERTX)) {
                declared = framework;
                log.info("Adhar Kit running on {}", framework);
            } else if (current != framework) {
                log.debug("Ignoring {} declaration: {} already declared", framework, current);
            }
        }
    }

    /** @return the declared framework, or {@code null} when no runtime has declared itself */
    public static Framework declaredFramework() {
        return declared;
    }

    /** @return true if running on Spring Boot */
    public static boolean isSpringBoot() {
        return detect() == Framework.SPRING_BOOT;
    }

    /** @return true if running on Quarkus */
    public static boolean isQuarkus() {
        return detect() == Framework.QUARKUS;
    }

    /** @return true if running on Micronaut */
    public static boolean isMicronaut() {
        return detect() == Framework.MICRONAUT;
    }

    /** @return true if running on Helidon */
    public static boolean isHelidon() {
        return detect() == Framework.HELIDON;
    }

    /** @return true if running on Vert.x */
    public static boolean isVertx() {
        return detect() == Framework.VERTX;
    }

    /**
     * Clears declarations, forced values and cached class lookups. Test-only escape hatch: a
     * production application never needs it.
     */
    public static void resetForTesting() {
        synchronized (FrameworkDetector.class) {
            declared = null;
            forced = null;
            lastReported = null;
            evidence = null;
        }
    }

    /** Force a specific framework, ahead of any declaration (for testing). */
    static void forceFramework(Framework framework) {
        forced = framework;
    }

    /** Re-evaluate the classpath with the given class-presence test (for testing). */
    static void useClassPresence(Predicate<String> classPresent) {
        evidence = new ClasspathEvidence(classPresent);
    }

    private static ClasspathEvidence evidence() {
        ClasspathEvidence result = evidence;
        if (result == null) {
            synchronized (FrameworkDetector.class) {
                result = evidence;
                if (result == null) {
                    result = new ClasspathEvidence(FrameworkDetector::isClassPresent);
                    evidence = result;
                }
            }
        }
        return result;
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, FrameworkDetector.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** Class lookups done once; the Vert.x context check is made on every call. */
    static final class ClasspathEvidence {

        private final boolean quarkus;
        private final boolean micronaut;
        private final boolean helidon;
        private final MethodHandle vertxCurrentContext;

        ClasspathEvidence(Predicate<String> classPresent) {
            this.quarkus = classPresent.test(QUARKUS_MARKER);
            this.micronaut = classPresent.test(MICRONAUT_MARKER);
            this.helidon = classPresent.test(HELIDON_SE_MARKER) || classPresent.test(HELIDON_MP_MARKER);
            this.vertxCurrentContext = classPresent.test(VERTX_MARKER) ? vertxCurrentContextHandle() : null;
        }

        Framework infer() {
            if (quarkus) {
                return Framework.QUARKUS;
            }
            if (micronaut) {
                return Framework.MICRONAUT;
            }
            if (helidon) {
                return Framework.HELIDON;
            }
            if (onVertxContext()) {
                return Framework.VERTX;
            }
            return Framework.OTHER;
        }

        private boolean onVertxContext() {
            if (vertxCurrentContext == null) {
                return false;
            }
            try {
                return vertxCurrentContext.invoke() != null;
            } catch (Throwable e) {
                return false;
            }
        }

        private static MethodHandle vertxCurrentContextHandle() {
            try {
                Class<?> vertx = Class.forName(VERTX_MARKER, false, FrameworkDetector.class.getClassLoader());
                Class<?> context = Class.forName("io.vertx.core.Context", false, vertx.getClassLoader());
                return MethodHandles.publicLookup().findStatic(vertx, "currentContext", MethodType.methodType(context));
            } catch (ReflectiveOperationException | LinkageError e) {
                return null;
            }
        }
    }
}
