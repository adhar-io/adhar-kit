package com.adhar.kit.batch.chunking;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * A chunked run's broker connection, read from the environment the {@code BatchJob} composition
 * sets (design 0025 §5.11) and from nothing else:
 *
 * <pre>
 * ADHAR_BATCH_CHUNKING_REQUESTS_&lt;key&gt;   envFrom of the request Queue's Secret &lt;queue&gt;-queue
 * ADHAR_BATCH_CHUNKING_REPLIES_&lt;key&gt;    envFrom of the reply Queue's Secret
 *     keys, case kept: host, port, vhost, queue, deadLetterQueue, username, passwordSecret, passwordKey,
 *                      exchange and routingKey (when the Queue binds one)
 * ADHAR_BATCH_CHUNKING_PASSWORD          the broker password (passwordSecret/passwordKey are pointers, never read)
 * </pre>
 *
 * <p>Both queues are on the platform's one broker, so one connection is built from the request
 * prefix; a reply prefix that names another host, port, vhost or user is a contradiction, not a
 * second connection. Nothing is validated when the settings are read: {@link #problems()}
 * lists what is missing, and the runner fails the pod closed with it (exit 2
 * {@code chunking-connection}).</p>
 *
 * @param requests the request queue (manager publishes, workers consume)
 * @param replies  the reply queue (workers publish, the manager consumes)
 * @param password the broker password, {@code null} when unset
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public record ChunkingSettings(Endpoint requests, Endpoint replies, String password) {

    /** Prefix of the request Queue's keys. */
    public static final String REQUESTS = "ADHAR_BATCH_CHUNKING_REQUESTS_";
    /** Prefix of the reply Queue's keys. */
    public static final String REPLIES = "ADHAR_BATCH_CHUNKING_REPLIES_";
    /** The broker password. */
    public static final String PASSWORD = "ADHAR_BATCH_CHUNKING_PASSWORD";

    /**
     * @param env reads one environment variable by its exact name ({@code null} when unset)
     * @return the settings, unvalidated
     */
    public static ChunkingSettings from(Function<String, String> env) {
        return new ChunkingSettings(Endpoint.read(REQUESTS, env), Endpoint.read(REPLIES, env), trim(env.apply(PASSWORD)));
    }

    /**
     * Manager and workers need the same keys: the manager publishes requests and reads replies,
     * workers read requests, publish replies and dead-letter poison chunks.
     *
     * @return what makes the connection unusable, each naming its variable; empty when usable
     */
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        for (String key : List.of("host", "port", "vhost", "queue", "deadLetterQueue", "username")) {
            if (requests.get(key) == null) {
                problems.add(REQUESTS + key + " is not set");
            }
        }
        if (requests.port() != null && requests.portNumber() < 0) {
            problems.add(REQUESTS + "port must be a port number, was '" + requests.port() + "'");
        }
        if (replies.queue() == null) {
            problems.add(REPLIES + "queue is not set");
        }
        if (replies.queue() != null && replies.queue().equals(requests.queue())) {
            problems.add(REPLIES + "queue names the request queue " + requests.queue()
                    + ": a worker would read its own replies as chunks");
        }
        for (String key : List.of("host", "port", "vhost", "username")) {
            String reply = replies.get(key);
            if (reply != null && requests.get(key) != null && !reply.equals(requests.get(key))) {
                problems.add(REPLIES + key + " is '" + reply + "' but " + REQUESTS + key + " is '" + requests.get(key)
                        + "': both queues must be on one broker, which the connection is built for");
            }
        }
        if (password == null) {
            problems.add(PASSWORD + " is not set");
        }
        return problems;
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /**
     * One Queue's connection keys, as its Secret publishes them.
     *
     * @param host            the broker host
     * @param port            its AMQP port, as text
     * @param vhost           the virtual host
     * @param queue           the queue
     * @param deadLetterQueue its dead-letter queue
     * @param username        the broker user
     * @param exchange        the exchange the queue is bound to, {@code null} for the default exchange
     * @param routingKey      the binding's routing key, {@code null} when there is no exchange
     */
    public record Endpoint(String host, String port, String vhost, String queue, String deadLetterQueue,
                           String username, String exchange, String routingKey) {

        static Endpoint read(String prefix, Function<String, String> env) {
            return new Endpoint(trim(env.apply(prefix + "host")), trim(env.apply(prefix + "port")),
                    trim(env.apply(prefix + "vhost")), trim(env.apply(prefix + "queue")),
                    trim(env.apply(prefix + "deadLetterQueue")), trim(env.apply(prefix + "username")),
                    trim(env.apply(prefix + "exchange")), trim(env.apply(prefix + "routingKey")));
        }

        String get(String key) {
            return switch (key) {
                case "host" -> host;
                case "port" -> port;
                case "vhost" -> vhost;
                case "queue" -> queue;
                case "deadLetterQueue" -> deadLetterQueue;
                case "username" -> username;
                default -> throw new IllegalArgumentException(key);
            };
        }

        /**
         * @return the port, or -1 when it is not a port number
         */
        public int portNumber() {
            try {
                int number = Integer.parseInt(port);
                return number > 0 && number <= 65535 ? number : -1;
            } catch (NumberFormatException ex) {
                return -1;
            }
        }

        /**
         * @return where a message for this queue is published: its exchange, or the default
         *         exchange ({@code ""}) when the Queue binds none
         */
        public String publishExchange() {
            return exchange == null ? "" : exchange;
        }

        /**
         * @return the routing key: the binding's when the Queue binds an exchange, else the queue's
         *         name (the default exchange routes by queue name)
         */
        public String publishRoutingKey() {
            return exchange == null ? queue : (routingKey == null ? queue : routingKey);
        }
    }
}
