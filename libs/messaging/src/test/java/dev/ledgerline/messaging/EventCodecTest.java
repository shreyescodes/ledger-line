package dev.ledgerline.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.event.EventEnvelope;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

class EventCodecTest {

    private static final UUID ID = UUID.fromString("0199c1f2-7a10-7000-8000-000000000101");
    private static final UUID TENANT = UUID.fromString("0199c1f2-0000-7000-8000-000000000001");

    private final EventCodec codec = new EventCodec();

    record Paid(String to, long amount, String note) {}

    @Test
    void writesPlainJsonAndLeavesAbsentValuesOut() {
        String json = codec.write(event(new Paid("bob", 25_000, null)));

        assertThat(json)
                .isEqualTo("{\"id\":\"" + ID + "\",\"type\":\"test.paid\",\"version\":1,\"tenantId\":\"" + TENANT
                        + "\",\"key\":\"bob\",\"occurredAt\":\"2026-11-02T09:30:00.123456Z\","
                        + "\"data\":{\"to\":\"bob\",\"amount\":25000}}");
    }

    @Test
    void readsBackWhatItWrote() {
        Paid paid = new Paid("bob", 25_000, null);

        EventEnvelope<JsonNode> read = codec.read(codec.write(event(paid)));

        assertThat(read.id()).isEqualTo(ID);
        assertThat(read.occurredAt()).isEqualTo(Instant.parse("2026-11-02T09:30:00.123456Z"));
        assertThat(codec.data(read, Paid.class)).isEqualTo(paid);
    }

    /** So that a producer can add a field without breaking anyone. */
    @Test
    void ignoresFieldsItDoesNotKnow() {
        String newer = codec.write(event(new Paid("bob", 25_000, null)))
                .replace("\"amount\":25000", "\"amount\":25000,\"channel\":\"app\"")
                .replace("\"version\":1", "\"version\":1,\"trace\":\"abc\"");

        assertThat(codec.data(codec.read(newer), Paid.class)).isEqualTo(new Paid("bob", 25_000, null));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "not json", "null", "[]", "42", "{}", "{\"id\":\"nope\"}"})
    void rejectsWhatIsNotAnEvent(String message) {
        assertThatThrownBy(() -> codec.read(message)).isInstanceOf(MalformedEventException.class);
    }

    @Test
    void rejectsDataThatDoesNotFit() {
        EventEnvelope<JsonNode> event =
                codec.read(codec.write(event(new Paid("bob", 25_000, null))).replace("25000", "\"a lot\""));

        assertThatThrownBy(() -> codec.data(event, Paid.class))
                .isInstanceOf(MalformedEventException.class)
                .hasMessageContaining(ID.toString());
    }

    private static EventEnvelope<Paid> event(Paid paid) {
        return new EventEnvelope<>(
                ID, "test.paid", 1, TENANT, paid.to(), Instant.parse("2026-11-02T09:30:00.123456Z"), paid);
    }
}
