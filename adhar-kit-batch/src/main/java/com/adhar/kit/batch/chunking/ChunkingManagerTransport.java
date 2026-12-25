package com.adhar.kit.batch.chunking;

import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.integration.chunk.ChunkRequest;
import org.springframework.batch.integration.chunk.ChunkResponse;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.SubscribableChannel;
import org.springframework.messaging.support.GenericMessage;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The manager pod's side of the two queues (design 0025 §5.11): it publishes each chunk request to
 * the request queue, with publisher confirms and as a mandatory, persistent message, so a chunk the
 * broker did not take fails the manager's chunk transaction instead of being lost; and it reads the
 * reply queue, discarding through the {@link StaleReplyGuard} every reply that does not belong to
 * the execution running now, before Spring Batch Integration counts anything.
 *
 * <p>It never declares a queue: the platform's {@code Queue} XRs do. A missing queue fails the step
 * (the reply consumer's passive declaration, or an unroutable request).</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Slf4j
public class ChunkingManagerTransport implements DisposableBean {

    /** The header naming the chunk's step, which a worker dispatches on. */
    public static final String STEP_HEADER = "adhar-batch-step";
    /** The header naming the chunk's job execution (for the logs and the dead-letter queue). */
    public static final String EXECUTION_HEADER = "adhar-batch-job-execution";
    /** The header carrying the chunk's sequence within its step execution. */
    public static final String SEQUENCE_HEADER = "adhar-batch-sequence";

    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(30);

    private final ChunkingSettings settings;
    private final ChunkCodec codec;
    private final StaleReplyGuard guard;
    private final CachingConnectionFactory connectionFactory;
    private final RabbitTemplate template;
    private final DirectChannel replies = new DirectChannel();
    private final AtomicReference<ReturnedMessage> returned = new AtomicReference<>();
    private final AtomicLong discarded = new AtomicLong();
    private final MessageChannel requests = (message, timeout) -> {
        publish((ChunkRequest<?>) message.getPayload());
        return true;
    };
    private SimpleMessageListenerContainer replyConsumer;

    /**
     * @param settings the run's connection settings, already checked
     * @param codec    encodes requests and decodes replies
     * @param guard    the stale-reply guard the manager step opens and closes
     */
    public ChunkingManagerTransport(ChunkingSettings settings, ChunkCodec codec, StaleReplyGuard guard) {
        this.settings = settings;
        this.codec = codec;
        this.guard = guard;
        this.connectionFactory = ChunkingConnections.connectionFactory(settings, "adhar-batch-manager", true);
        this.template = new RabbitTemplate(connectionFactory);
        template.setMandatory(true);
        template.setReturnsCallback(returned::set);
    }

    /**
     * @return the channel the manager step's writer sends chunk requests to
     */
    public MessageChannel requests() {
        return requests;
    }

    /**
     * @return the channel admitted replies arrive on, which the writer's reply router subscribes to
     */
    public SubscribableChannel replies() {
        return replies;
    }

    /**
     * @return the stale-reply guard
     */
    public StaleReplyGuard guard() {
        return guard;
    }

    /**
     * @return how many replies the guard has discarded (stale, duplicate) or could not read
     */
    public long discardedReplies() {
        return discarded.get();
    }

    /**
     * Starts reading the reply queue, once: called when a manager step starts. Replies already in
     * the queue are read and judged by the guard like any other.
     */
    public synchronized void startReplies() {
        if (replyConsumer != null && replyConsumer.isRunning()) {
            return;
        }
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(settings.replies().queue());
        container.setAcknowledgeMode(AcknowledgeMode.AUTO);
        container.setAutoDeclare(false);
        container.setPrefetchCount(50);
        container.setDefaultRequeueRejected(false);
        container.setMessageListener(this::onReply);
        container.afterPropertiesSet();
        container.start();
        replyConsumer = container;
        log.info("Reading chunk replies from queue {}", settings.replies().queue());
    }

    private void onReply(Message message) {
        ChunkResponse response;
        try {
            response = codec.decode(message.getBody(), ChunkResponse.class);
        } catch (ChunkCodec.UnreadableChunkException ex) {
            discarded.incrementAndGet();
            // Rejected without requeue: the reply Queue's dead-letter queue keeps it, if it has one.
            throw new AmqpRejectAndDontRequeueException("Unreadable chunk reply: " + ex.getMessage(), ex);
        }
        StaleReplyGuard.Verdict verdict = guard.admit(response);
        if (!verdict.admitted()) {
            discarded.incrementAndGet();
            log.info("Discarded a chunk reply (chunk {}, {}): {}", response.getSequence(),
                    response.isSuccessful() ? "succeeded" : "failed", verdict.reason());
            return;
        }
        replies.send(new GenericMessage<>(response));
    }

    private void publish(ChunkRequest<?> request) {
        StepExecution step = request.getStepContribution().getStepExecution();
        MessageProperties properties = new MessageProperties();
        properties.setContentType(ChunkCodec.CONTENT_TYPE);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setHeader(STEP_HEADER, step.getStepName());
        properties.setHeader(EXECUTION_HEADER, step.getJobExecution().getId());
        properties.setHeader(SEQUENCE_HEADER, request.getSequence());
        Message message = new Message(codec.encode(request), properties);
        String exchange = settings.requests().publishExchange();
        String routingKey = settings.requests().publishRoutingKey();
        returned.set(null);
        template.invoke(operations -> {
            operations.send(exchange, routingKey, message);
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT.toMillis());
            return null;
        });
        ReturnedMessage back = returned.getAndSet(null);
        if (back != null) {
            throw new AmqpException("Chunk " + request.getSequence() + " could not be routed to queue "
                    + settings.requests().queue() + " (exchange '" + exchange + "', routing key '" + routingKey + "'): "
                    + back.getReplyText() + ". Is the request Queue declared?");
        }
    }

    @Override
    public synchronized void destroy() {
        if (replyConsumer != null) {
            replyConsumer.stop();
            replyConsumer.destroy();
            replyConsumer = null;
        }
        connectionFactory.destroy();
    }
}
