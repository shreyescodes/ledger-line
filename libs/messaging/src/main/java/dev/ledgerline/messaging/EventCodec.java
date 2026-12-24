package dev.ledgerline.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.ledgerline.common.event.EventEnvelope;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Events to JSON and back. It has its own mapper on purpose: changing how a service's web API
 * writes JSON must never change the events it publishes.
 */
public final class EventCodec {

    private static final TypeReference<EventEnvelope<JsonNode>> ENVELOPE = new TypeReference<>() {};

    private final JsonMapper json = JsonMapper.builder()
            // Consumers ignore fields they don't know, so producers can add them (ADR-0018).
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    public String write(EventEnvelope<?> event) {
        return json.writeValueAsString(event);
    }

    /**
     * Reads the envelope and leaves the data as a tree, because what it is depends on the type.
     *
     * @throws MalformedEventException if this isn't an event. Trying again won't help.
     */
    public EventEnvelope<JsonNode> read(String message) {
        if (message == null) {
            throw new MalformedEventException("the message has no body", null);
        }
        try {
            EventEnvelope<JsonNode> event = json.readValue(message, ENVELOPE);
            if (event == null) {
                throw new MalformedEventException("the message is a JSON null", null);
            }
            return event;
        } catch (JacksonException e) {
            throw new MalformedEventException("not an event: " + e.getOriginalMessage(), e);
        }
    }

    /**
     * Reads an event's data as the consumer's own type.
     *
     * @throws MalformedEventException if the data doesn't fit the type
     */
    public <T> T data(EventEnvelope<JsonNode> event, Class<T> type) {
        try {
            return json.treeToValue(event.data(), type);
        } catch (JacksonException e) {
            throw new MalformedEventException(
                    "event " + event.id() + " has unusable data: " + e.getOriginalMessage(), e);
        }
    }
}
