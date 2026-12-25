package com.adhar.kit.commons.framework;

import com.adhar.kit.commons.framework.spring.SpringBootFrameworkDeclaration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.boot.SpringApplicationRunListener;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class FrameworkDetectorTest {

    @AfterEach
    void tearDown() {
        FrameworkDetector.resetForTesting();
    }

    private static void classpath(String... present) {
        Set<String> classes = Set.of(present);
        FrameworkDetector.useClassPresence(classes::contains);
    }

    @Test
    void springBootClassesAloneAreNotEvidenceOfASpringBootApplication() {
        // This test classpath carries Spring Boot, exactly like every application using the
        // starter. Until Spring Boot starts, nothing is running on it.
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.OTHER);
        assertThat(FrameworkDetector.isSpringBoot()).isFalse();
    }

    @Test
    void aStartedSpringApplicationDeclaresSpringBoot() {
        SpringApplication app = new SpringApplication(Empty.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext ignored = app.run()) {
            assertThat(FrameworkDetector.detect()).isEqualTo(Framework.SPRING_BOOT);
            assertThat(FrameworkDetector.isSpringBoot()).isTrue();
        }
    }

    @Test
    void theRunListenerIsRegisteredForSpringBoot() {
        assertThat(SpringFactoriesLoader.forDefaultResourceLocation()
                .load(SpringApplicationRunListener.class,
                        SpringFactoriesLoader.ArgumentResolver.of(SpringApplication.class, new SpringApplication())
                                .and(String[].class, new String[0])))
                .anyMatch(SpringBootFrameworkDeclaration.class::isInstance);
    }

    @Test
    void quarkusOnTheClasspathWinsOverTheStartersSpringAndVertxJars() {
        classpath(FrameworkDetector.QUARKUS_MARKER, FrameworkDetector.VERTX_MARKER,
                "org.springframework.boot.SpringApplication");
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.QUARKUS);
    }

    @Test
    void micronautOnTheClasspathIsDetected() {
        classpath(FrameworkDetector.MICRONAUT_MARKER, "org.springframework.boot.SpringApplication");
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.MICRONAUT);
    }

    @Test
    void helidonSeAndMpAreDetected() {
        classpath(FrameworkDetector.HELIDON_SE_MARKER);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.HELIDON);
        classpath(FrameworkDetector.HELIDON_MP_MARKER);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.HELIDON);
    }

    @Test
    void vertxClassesOffAVertxThreadAreNotEvidence() {
        classpath(FrameworkDetector.VERTX_MARKER);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.OTHER);
    }

    @Test
    void nothingOnTheClasspathIsOther() {
        classpath();
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.OTHER);
    }

    @Test
    void aDeclarationBeatsClasspathEvidence() {
        classpath(FrameworkDetector.QUARKUS_MARKER);
        FrameworkDetector.declare(Framework.SPRING_BOOT);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.SPRING_BOOT);
        assertThat(FrameworkDetector.declaredFramework()).isEqualTo(Framework.SPRING_BOOT);
    }

    @Test
    void aContainerFrameworkReplacesAVertxDeclaration() {
        FrameworkDetector.declare(Framework.VERTX);
        FrameworkDetector.declare(Framework.QUARKUS);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.QUARKUS);
    }

    @Test
    void vertxDoesNotReplaceAContainerFramework() {
        FrameworkDetector.declare(Framework.SPRING_BOOT);
        FrameworkDetector.declare(Framework.VERTX);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.SPRING_BOOT);
    }

    @Test
    void theFirstContainerDeclarationStays() {
        FrameworkDetector.declare(Framework.HELIDON);
        FrameworkDetector.declare(Framework.MICRONAUT);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.HELIDON);
    }

    @Test
    void otherAndNullDeclarationsAreIgnored() {
        FrameworkDetector.declare(null);
        FrameworkDetector.declare(Framework.OTHER);
        assertThat(FrameworkDetector.declaredFramework()).isNull();
    }

    @Test
    void anUndeclaredAnswerIsNotFrozen() {
        classpath();
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.OTHER);
        FrameworkDetector.declare(Framework.MICRONAUT);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.MICRONAUT);
    }

    @Test
    void forceFramework_shouldOverrideDetection() {
        FrameworkDetector.forceFramework(Framework.QUARKUS);
        assertThat(FrameworkDetector.detect()).isEqualTo(Framework.QUARKUS);
        assertThat(FrameworkDetector.isQuarkus()).isTrue();
        assertThat(FrameworkDetector.isSpringBoot()).isFalse();
        assertThat(FrameworkDetector.isMicronaut()).isFalse();
        assertThat(FrameworkDetector.isHelidon()).isFalse();
        assertThat(FrameworkDetector.isVertx()).isFalse();
    }

    @Test
    void resetForTesting_clearsDeclarations() {
        FrameworkDetector.declare(Framework.HELIDON);
        FrameworkDetector.resetForTesting();
        assertThat(FrameworkDetector.declaredFramework()).isNull();
    }

    @Configuration(proxyBeanMethods = false)
    static class Empty {
    }
}
