package dev.ledgerline.testsupport.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The event schemas on the classpath ({@code event-schemas/<type>/<major>.<minor>.json}). */
public final class EventSchemas {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final SchemaRegistry REGISTRY =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private static final Pattern FILE = Pattern.compile("/([^/]+)/(\\d+)\\.(\\d+)\\.json$");
    private static final List<Released> ALL = load();

    private EventSchemas() {}

    /** One schema file. */
    public record Released(String type, int major, int minor, JsonNode schema) {

        /** The sample events the schema documents. Consumers must be able to read all of them. */
        public List<String> examples() {
            List<String> examples = new ArrayList<>();
            schema.path("examples").forEach(example -> examples.add(example.toString()));
            return examples;
        }

        @Override
        public String toString() {
            return type + " " + major + "." + minor;
        }
    }

    /** Every schema, by type and then by version. */
    public static List<Released> all() {
        return ALL;
    }

    private static List<Released> load() {
        try {
            List<Released> all = new ArrayList<>();
            for (Resource file :
                    new PathMatchingResourcePatternResolver().getResources("classpath*:event-schemas/*/*.json")) {
                all.add(read(file));
            }
            all.sort(Comparator.comparing(Released::type)
                    .thenComparingInt(Released::major)
                    .thenComparingInt(Released::minor));
            return List.copyOf(all);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks a published event against the newest schema of its type and version. Stricter than a
     * consumer would be: a field the schema doesn't mention fails, so nothing leaves undocumented.
     */
    public static void assertPublishable(String event) {
        JsonNode json = JSON.readTree(event);
        String type = json.path("type").asString("");
        int version = json.path("version").asInt(0);
        Released newest = ALL.stream()
                .filter(schema -> schema.type().equals(type) && schema.major() == version)
                .reduce((older, newer) -> newer)
                .orElseThrow(() -> new AssertionError("no schema for " + type + " version " + version));
        assertThat(problems(closed(newest.schema().deepCopy()), json))
                .as("%s against %s", event, newest)
                .isEmpty();
    }

    /** What is wrong with an event according to a schema; empty if nothing is. */
    public static List<String> problems(JsonNode schema, JsonNode event) {
        return REGISTRY
                .getSchema(schema)
                .validate(event, context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)))
                .stream()
                .map(Error::toString)
                .toList();
    }

    private static JsonNode closed(JsonNode schema) {
        if (schema instanceof ObjectNode object && object.path("properties").isObject()) {
            object.put("additionalProperties", false);
            object.get("properties").forEach(EventSchemas::closed);
        }
        return schema;
    }

    private static Released read(Resource file) throws IOException {
        Matcher path = FILE.matcher(file.getURL().getPath());
        if (!path.find()) {
            throw new IllegalStateException(file + " isn't named event-schemas/<type>/<major>.<minor>.json");
        }
        try (InputStream content = file.getInputStream()) {
            return new Released(
                    path.group(1),
                    Integer.parseInt(path.group(2)),
                    Integer.parseInt(path.group(3)),
                    JSON.readTree(content));
        }
    }
}
