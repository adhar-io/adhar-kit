package com.adhar.kit.batch.support;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One RabbitMQ 4 broker for the JVM's chunking tests, and per test a request and a reply queue
 * declared as the platform's {@code Queue} composition declares them (classic, durable, each with
 * its {@code <queue>-dlq} through the default exchange), and the {@code ADHAR_BATCH_CHUNKING_*}
 * variables the {@code BatchJob} composition mounts for them.
 */
public final class RabbitQueues {

    private static final String IMAGE = "rabbitmq:4.2-management-alpine";
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static RabbitMQContainer container;
    private static CachingConnectionFactory admin;

    private final String requests;
    private final String replies;

    private RabbitQueues(String requests, String replies) {
        this.requests = requests;
        this.replies = replies;
    }

    private static synchronized RabbitMQContainer container() {
        if (container == null) {
            RabbitMQContainer started = new RabbitMQContainer(IMAGE);
            started.start();
            container = started;
            admin = new CachingConnectionFactory(started.getHost(), started.getAmqpPort());
            admin.setUsername(started.getAdminUsername());
            admin.setPassword(started.getAdminPassword());
        }
        return container;
    }

    /**
     * @param name a prefix for the queues
     * @return freshly declared request and reply queues with their dead-letter queues
     */
    public static RabbitQueues declare(String name) {
        container();
        int n = SEQUENCE.incrementAndGet();
        RabbitQueues queues = new RabbitQueues(name + "-" + n + "-requests", name + "-" + n + "-replies");
        RabbitAdmin rabbit = new RabbitAdmin(admin);
        for (String queue : new String[] {queues.requests, queues.replies}) {
            rabbit.declareQueue(QueueBuilder.durable(queue + "-dlq").build());
            Queue declared = QueueBuilder.durable(queue).deadLetterExchange("").deadLetterRoutingKey(queue + "-dlq").build();
            rabbit.declareQueue(declared);
        }
        return queues;
    }

    /**
     * @return the variables of both queues and the password, as Spring properties
     */
    public Map<String, Object> environment() {
        RabbitMQContainer broker = container();
        Map<String, Object> env = new LinkedHashMap<>();
        for (String[] side : new String[][] {{"REQUESTS", requests}, {"REPLIES", replies}}) {
            String prefix = "ADHAR_BATCH_CHUNKING_" + side[0] + "_";
            env.put(prefix + "host", broker.getHost());
            env.put(prefix + "port", String.valueOf(broker.getAmqpPort()));
            env.put(prefix + "vhost", "/");
            env.put(prefix + "queue", side[1]);
            env.put(prefix + "deadLetterQueue", side[1] + "-dlq");
            env.put(prefix + "username", broker.getAdminUsername());
            env.put(prefix + "passwordSecret", "adhar-broker");
            env.put(prefix + "passwordKey", "password");
        }
        env.put("ADHAR_BATCH_CHUNKING_PASSWORD", broker.getAdminPassword());
        return env;
    }

    /** @return the request queue */
    public String requests() {
        return requests;
    }

    /** @return the reply queue */
    public String replies() {
        return replies;
    }

    /**
     * @param queue a queue
     * @return how many messages are ready in it
     */
    public static int depth(String queue) {
        Properties properties = new RabbitAdmin(admin).getQueueProperties(queue);
        return properties == null ? -1 : ((Number) properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT)).intValue();
    }

    /**
     * @param queue a queue
     * @return its next message, {@code null} when it has none
     */
    public static Message take(String queue) {
        return new RabbitTemplate(admin).receive(queue);
    }

    /**
     * @param queue   a queue
     * @param message published to it through the default exchange
     */
    public static void publish(String queue, Message message) {
        new RabbitTemplate(admin).send("", queue, message);
    }
}
