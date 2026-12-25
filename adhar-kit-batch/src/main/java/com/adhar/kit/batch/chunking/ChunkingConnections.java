package com.adhar.kit.batch.chunking;

import com.rabbitmq.client.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

/**
 * Builds a chunked run's broker connection from {@link ChunkingSettings}: one per pod, from the
 * request prefix (both Queues are on the platform's one broker).
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
final class ChunkingConnections {

    private ChunkingConnections() {
    }

    /**
     * @param settings   the run's connection settings, already checked ({@link ChunkingSettings#problems()})
     * @param name       the connection's name in the broker's management UI
     * @param confirming whether channels confirm what they publish (the manager's) or may be transactional
     *                   (the worker's: a channel cannot be both)
     * @return a connection factory; nothing connects until it is first used
     */
    static CachingConnectionFactory connectionFactory(ChunkingSettings settings, String name, boolean confirming) {
        ConnectionFactory rabbit = new ConnectionFactory();
        // Only what is set: a context with unusable settings still starts, and the runner then
        // fails the pod closed on ChunkingSettings.problems() instead of a stack trace here.
        ChunkingSettings.Endpoint requests = settings.requests();
        if (requests.host() != null) {
            rabbit.setHost(requests.host());
        }
        if (requests.portNumber() > 0) {
            rabbit.setPort(requests.portNumber());
        }
        if (requests.vhost() != null) {
            rabbit.setVirtualHost(requests.vhost());
        }
        if (requests.username() != null) {
            rabbit.setUsername(requests.username());
        }
        if (settings.password() != null) {
            rabbit.setPassword(settings.password());
        }
        rabbit.setAutomaticRecoveryEnabled(false);
        CachingConnectionFactory factory = new CachingConnectionFactory(rabbit);
        factory.setConnectionNameStrategy(ignored -> name);
        if (confirming) {
            factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.SIMPLE);
            factory.setPublisherReturns(true);
        }
        return factory;
    }
}
