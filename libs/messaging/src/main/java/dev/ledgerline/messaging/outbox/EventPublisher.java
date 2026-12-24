package dev.ledgerline.messaging.outbox;

import java.util.concurrent.CompletableFuture;

/** Sends one message to the broker. The future completes when the broker has stored it safely. */
@FunctionalInterface
public interface EventPublisher {

    CompletableFuture<?> send(String topic, String key, String payload);
}
