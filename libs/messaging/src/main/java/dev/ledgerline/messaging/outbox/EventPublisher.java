package dev.ledgerline.messaging.outbox;

import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;

/** Sends one message to the broker. The future completes when the broker has stored it safely. */
@FunctionalInterface
public interface EventPublisher {

    CompletableFuture<?> send(ProducerRecord<String, String> message);
}
