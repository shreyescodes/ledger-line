package dev.ledgerline.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.testsupport.events.EventSchemas;
import dev.ledgerline.testsupport.events.EventSchemas.Released;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Every event schema is sound, and every new minor version is compatible with the one before. */
class EventSchemasTest {

    private static final JsonMapper JSON = JsonMapper.shared();

    static List<Released> schemas() {
        return EventSchemas.all();
    }

    @ParameterizedTest
    @MethodSource("schemas")
    void aSchemaDescribesItselfAndItsExamples(Released released) {
        assertThat(released.schema().path("$id").asString())
                .isEqualTo("urn:ledgerline:event:" + released.type() + ":" + released.major() + "." + released.minor());
        JsonNode properties = released.schema().path("properties");
        assertThat(properties.path("type").path("const").asString()).isEqualTo(released.type());
        assertThat(properties.path("version").path("const").asInt()).isEqualTo(released.major());
        assertThat(released.examples()).isNotEmpty().allSatisfy(EventSchemas::assertPublishable);
    }

    @Test
    void everyMinorVersionIsCompatibleWithTheOneBefore() {
        Released previous = null;
        for (Released current : schemas()) {
            boolean next =
                    previous != null && previous.type().equals(current.type()) && previous.major() == current.major();
            assertThat(current.minor())
                    .as("%s follows the version before it without a gap", current)
                    .isEqualTo(next ? previous.minor() + 1 : 0);
            if (next) {
                assertCompatible(previous, current);
            }
            previous = current;
        }
    }

    /** The checker itself: what it must let through. */
    @Test
    void addingAnOptionalPropertyIsCompatible() {
        ObjectNode newer = entryPosted().deepCopy();
        data(newer).putObject("channel").put("type", "string");
        newer.put("description", "Better words");

        assertThat(SchemaCompatibility.breaks(entryPosted(), newer)).isEmpty();
    }

    static Stream<Arguments> breakingChanges() {
        return Stream.of(
                Arguments.of(
                        "removing a property", change(s -> data(s).remove("reference")), "data.reference: removed"),
                Arguments.of(
                        "changing a type",
                        change(s -> ((ObjectNode) data(s).get("amount")).put("type", "string")),
                        "data.amount: type changed"),
                Arguments.of(
                        "adding a required property",
                        change(s -> {
                            data(s).putObject("channel").put("type", "string");
                            required(s).add("channel");
                        }),
                        "channel became required"),
                Arguments.of(
                        "making a property optional", change(s -> required(s).remove(0)), "entryId became optional"),
                Arguments.of(
                        "adding an enum value",
                        change(s -> ((ArrayNode) data(s).get("side").get("enum")).add("BOTH")),
                        "data.side: enum changed"),
                Arguments.of(
                        "tightening a limit",
                        change(s -> ((ObjectNode) data(s).get("amount")).put("maximum", 1_000)),
                        "data.amount: maximum changed"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("breakingChanges")
    void theCheckerCatches(String change, JsonNode newer, String expected) {
        assertThat(SchemaCompatibility.breaks(entryPosted(), newer))
                .as(change)
                .singleElement()
                .asString()
                .contains(expected);
    }

    private static void assertCompatible(Released older, Released newer) {
        assertThat(SchemaCompatibility.breaks(older.schema(), newer.schema()))
                .as("%s breaks %s; make it version %d.0 instead", newer, older, newer.major() + 1)
                .isEmpty();
        // The same promise, checked with real events: each version accepts the other's.
        newer.examples()
                .forEach(event -> assertThat(EventSchemas.problems(older.schema(), JSON.readTree(event)))
                        .isEmpty());
        older.examples()
                .forEach(event -> assertThat(EventSchemas.problems(newer.schema(), JSON.readTree(event)))
                        .isEmpty());
    }

    private static JsonNode change(java.util.function.Consumer<ObjectNode> edit) {
        ObjectNode copy = entryPosted().deepCopy();
        edit.accept(copy);
        return copy;
    }

    private static ObjectNode entryPosted() {
        return (ObjectNode) schemas().stream()
                .filter(schema ->
                        schema.type().equals("ledger.entry.posted") && schema.major() == 1 && schema.minor() == 0)
                .findFirst()
                .orElseThrow()
                .schema();
    }

    private static ObjectNode data(JsonNode schema) {
        return (ObjectNode) schema.get("properties").get("data").get("properties");
    }

    private static ArrayNode required(JsonNode schema) {
        return (ArrayNode) schema.get("properties").get("data").get("required");
    }
}
