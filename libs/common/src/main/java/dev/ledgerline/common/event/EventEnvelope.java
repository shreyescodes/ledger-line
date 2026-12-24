package dev.ledgerline.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What every event carries, whatever it is about (ADR-0018).
 *
 * @param id identifies the event, not the delivery: a redelivered event has the same id, which is
 *     how consumers recognise it
 * @param type what happened, in the past tense, such as {@code ledger.entry.posted}
 * @param version major version of {@code data}. Within one version only optional fields are added;
 *     anything else is a new version.
 * @param key the Kafka key. Events with the same key are delivered in order.
 * @param occurredAt when it happened, not when it was published
 */
public record EventEnvelope<T>(
        UUID id, String type, int version, UUID tenantId, String key, Instant occurredAt, T data) {

    public EventEnvelope {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(data, "data");
        if (type.isBlank() || key.isBlank()) {
            throw new IllegalArgumentException("an event needs a type and a key");
        }
        if (version < 1) {
            throw new IllegalArgumentException("event versions start at 1, got " + version);
        }
    }
}
