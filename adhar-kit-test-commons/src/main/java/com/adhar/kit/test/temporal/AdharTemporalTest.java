package com.adhar.kit.test.temporal;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A Temporal worker's integration test (design 0029 §10.2, T4-K2): the whole application on the
 * Temporal starter's in-process test server, with the platform's connection settings switched off.
 *
 * <pre>{@code
 * @AdharTemporalTest
 * class OrderWorkerIT {
 *     @Autowired WorkflowClient client;
 *     @Value("${adhar.temporal.task-queue}") String queue;
 *
 *     @Test
 *     void anOrderRunsThroughTheSpringWiredWorker() {
 *         OrderWorkflow order = client.newWorkflowStub(OrderWorkflow.class,
 *                 WorkflowOptions.newBuilder().setTaskQueue(queue).setWorkflowId("order-1").build());
 *         assertThat(order.fulfil(request).status()).isEqualTo(COMPLETED);
 *     }
 * }
 * }</pre>
 *
 * <p>Whatever {@code application.properties} or the environment says about the platform - a
 * frontend address, TLS and its CA, a Keycloak client - the test talks to the in-process server in
 * plain text and without a token: a test host has neither the CA file nor the client secret, and a
 * half-present OIDC configuration would make {@code adhar-kit-temporal} refuse the start. The
 * search attributes are not stamped, because the test server has none registered. The workers,
 * the task queue, auto-discovery and every bean of the application stay as they are. The test's own
 * {@code properties} still win. The starter's {@code TestWorkflowEnvironment} is a bean, so a test
 * can autowire it to skip time.</p>
 *
 * <p>Needs {@code io.temporal:temporal-testing} on the test classpath; this module only provides it.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@SpringBootTest
public @interface AdharTemporalTest {

    /**
     * @return the configuration classes, as {@link SpringBootTest#classes()}
     */
    @AliasFor(annotation = SpringBootTest.class, attribute = "classes")
    Class<?>[] classes() default {};

    /**
     * @return extra properties, as {@link SpringBootTest#properties()}; they win over the kit's
     */
    @AliasFor(annotation = SpringBootTest.class, attribute = "properties")
    String[] properties() default {};

    /**
     * @return the web environment, as {@link SpringBootTest#webEnvironment()}; {@code NONE} unless the
     *         test reads the actuator over HTTP
     */
    @AliasFor(annotation = SpringBootTest.class, attribute = "webEnvironment")
    SpringBootTest.WebEnvironment webEnvironment() default SpringBootTest.WebEnvironment.NONE;
}
