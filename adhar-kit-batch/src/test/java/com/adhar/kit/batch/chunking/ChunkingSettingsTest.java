package com.adhar.kit.batch.chunking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkingSettingsTest {

    private static Map<String, String> complete() {
        Map<String, String> env = new HashMap<>();
        for (String side : new String[] {"REQUESTS", "REPLIES"}) {
            String prefix = "ADHAR_BATCH_CHUNKING_" + side + "_";
            env.put(prefix + "host", "rabbitmq.adhar-system.svc.cluster.local");
            env.put(prefix + "port", "5672");
            env.put(prefix + "vhost", "acme");
            env.put(prefix + "queue", "acme.scoring-" + side.toLowerCase());
            env.put(prefix + "deadLetterQueue", "acme.scoring-" + side.toLowerCase() + "-dlq");
            env.put(prefix + "username", "org-acme");
            env.put(prefix + "passwordSecret", "tenant-acme-delivery");
            env.put(prefix + "passwordKey", "rabbitmq-password");
        }
        env.put("ADHAR_BATCH_CHUNKING_PASSWORD", "s3cret");
        return env;
    }

    @Test
    @DisplayName("the composition's variables, case kept, make a usable connection; passwordSecret/Key are never read")
    void complete_settings_have_no_problems() {
        Map<String, String> env = complete();
        ChunkingSettings settings = ChunkingSettings.from(env::get);

        assertThat(settings.problems()).isEmpty();
        assertThat(settings.requests().portNumber()).isEqualTo(5672);
        assertThat(settings.requests().publishExchange()).as("the default exchange").isEmpty();
        assertThat(settings.requests().publishRoutingKey()).isEqualTo("acme.scoring-requests");
        assertThat(settings.password()).isEqualTo("s3cret");
        assertThat(settings.toString()).doesNotContain("tenant-acme-delivery");
    }

    @Test
    @DisplayName("a Queue bound to an exchange is published to through it, with its routing key")
    void exchange_binding_is_used() {
        Map<String, String> env = complete();
        env.put("ADHAR_BATCH_CHUNKING_REQUESTS_exchange", "acme.batch");
        env.put("ADHAR_BATCH_CHUNKING_REQUESTS_routingKey", "scoring");
        ChunkingSettings settings = ChunkingSettings.from(env::get);

        assertThat(settings.requests().publishExchange()).isEqualTo("acme.batch");
        assertThat(settings.requests().publishRoutingKey()).isEqualTo("scoring");
    }

    @Test
    @DisplayName("every missing or contradictory variable is named, so the pod fails closed with all of them")
    void every_problem_is_named() {
        Map<String, String> env = complete();
        env.remove("ADHAR_BATCH_CHUNKING_REQUESTS_deadLetterQueue");
        env.remove("ADHAR_BATCH_CHUNKING_PASSWORD");
        env.put("ADHAR_BATCH_CHUNKING_REQUESTS_port", "amqp");
        env.put("ADHAR_BATCH_CHUNKING_REPLIES_host", "elsewhere");

        assertThat(ChunkingSettings.from(env::get).problems()).containsExactlyInAnyOrder(
                "ADHAR_BATCH_CHUNKING_REQUESTS_deadLetterQueue is not set",
                "ADHAR_BATCH_CHUNKING_REQUESTS_port must be a port number, was 'amqp'",
                "ADHAR_BATCH_CHUNKING_REPLIES_port is '5672' but ADHAR_BATCH_CHUNKING_REQUESTS_port is 'amqp': both "
                        + "queues must be on one broker, which the connection is built for",
                "ADHAR_BATCH_CHUNKING_REPLIES_host is 'elsewhere' but ADHAR_BATCH_CHUNKING_REQUESTS_host is "
                        + "'rabbitmq.adhar-system.svc.cluster.local': both queues must be on one broker, which the "
                        + "connection is built for",
                "ADHAR_BATCH_CHUNKING_PASSWORD is not set");
    }

    @Test
    @DisplayName("nothing set: every required variable is missing, and building a connection from it does not throw")
    void nothing_set() {
        ChunkingSettings settings = ChunkingSettings.from(name -> null);

        assertThat(settings.problems()).contains("ADHAR_BATCH_CHUNKING_REQUESTS_host is not set",
                "ADHAR_BATCH_CHUNKING_REPLIES_queue is not set", "ADHAR_BATCH_CHUNKING_PASSWORD is not set");
        ChunkingConnections.connectionFactory(settings, "test", true).destroy();
    }

    @Test
    @DisplayName("a reply queue that is the request queue is refused: a worker would read replies as chunks")
    void same_queue_is_refused() {
        Map<String, String> env = complete();
        env.put("ADHAR_BATCH_CHUNKING_REPLIES_queue", env.get("ADHAR_BATCH_CHUNKING_REQUESTS_queue"));

        assertThat(ChunkingSettings.from(env::get).problems()).singleElement().asString()
                .contains("names the request queue");
    }
}
