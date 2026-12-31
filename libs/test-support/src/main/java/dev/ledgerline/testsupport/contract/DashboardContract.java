package dev.ledgerline.testsupport.contract;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.testsupport.events.EventSchemas;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * What the dashboard expects of a service: {@code web/ops-dashboard/openapi.yaml}, from which its
 * TypeScript types are generated. A test sends real requests and has them checked here together with
 * the answers, so the build fails when the service and the file drift apart (ADR-0046).
 */
public final class DashboardContract {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final JsonNode DOCUMENT = read();
    private static final Set<String> METHODS = Set.of("get", "post", "put", "delete", "patch");

    private final List<Operation> operations = new ArrayList<>();
    private final Set<String> unchecked = new TreeSet<>();

    /** @param path a template as in the file, but without the prefix for the dashboard's proxy */
    private record Operation(String method, String path, JsonNode definition, Set<String> parameters) {

        String name() {
            return method + " " + path;
        }

        boolean matches(String otherMethod, String otherPath) {
            return method.equals(otherMethod) && Pattern.matches(path.replaceAll("\\{[^/]+}", "[^/]+"), otherPath);
        }
    }

    private DashboardContract(String prefix) {
        for (Map.Entry<String, JsonNode> path : DOCUMENT.get("paths").properties()) {
            if (!path.getKey().startsWith(prefix + "/")) {
                continue;
            }
            for (Map.Entry<String, JsonNode> entry : path.getValue().properties()) {
                if (METHODS.contains(entry.getKey())) {
                    Operation operation = new Operation(
                            entry.getKey().toUpperCase(Locale.ROOT),
                            path.getKey().substring(prefix.length()),
                            entry.getValue(),
                            queryParameters(entry.getValue()));
                    operations.add(operation);
                    unchecked.add(operation.name());
                    operation.parameters().forEach(name -> unchecked.add(operation.name() + "?" + name));
                }
            }
        }
        // "/recent" before "/{paymentId}", which would match it too.
        operations.sort(Comparator.comparing(operation -> operation.path().contains("{")));
        assertThat(operations).as("operations below %s", prefix).isNotEmpty();
    }

    /**
     * The part of the contract that one service has to keep.
     *
     * @param service as in the paths of the file, e.g. {@code payment}
     */
    public static DashboardContract of(String service) {
        return new DashboardContract("/api/" + service);
    }

    /**
     * Checks one request that succeeded, and its answer. For a stream, {@code received} is the data of
     * one event.
     *
     * @param path with the query, if there is one
     * @param sent the request's body; null if there was none
     */
    public void check(String method, String path, String sent, int status, String received) {
        URI uri = URI.create(path);
        Operation operation = operations.stream()
                .filter(one -> one.matches(method, uri.getPath()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the contract has no " + method + " " + uri.getPath()));
        unchecked.remove(operation.name());
        if (uri.getQuery() != null) {
            for (String pair : uri.getQuery().split("&", -1)) {
                String name = pair.split("=", 2)[0];
                assertThat(operation.parameters())
                        .as("parameters of %s", operation.name())
                        .contains(name);
                unchecked.remove(operation.name() + "?" + name);
            }
        }
        JsonNode request = operation.definition().at("/requestBody/content/application~1json/schema");
        assertThat(sent == null).as("%s has no body", operation.name()).isEqualTo(request.isMissingNode());
        if (sent != null) {
            assertValid("request to " + operation.name(), request, sent);
        }
        JsonNode response = resolve(operation.definition().path("responses").path(Integer.toString(status)));
        assertThat(response.isMissingNode())
                .as("%s may answer %d: %s", operation.name(), status, received)
                .isFalse();
        JsonNode content = response.path("content");
        JsonNode schema = content.has("text/event-stream")
                ? content.path("text/event-stream").path("x-event-data")
                : content.path("application/json").path("schema");
        assertValid("answer to " + operation.name(), schema, received);
    }

    /** Fails if there is an operation, or a parameter of one, that no request has used. */
    public void assertEverythingChecked() {
        assertThat(unchecked).as("in the contract, but not checked").isEmpty();
    }

    /** Checks a piece of JSON against one of the named schemas. */
    public static void assertMatches(String schema, String json) {
        assertValid(schema, schema(schema), json);
    }

    /** The values of a named enum. The dashboard can't show, or offer, any other. */
    public static List<String> valuesOf(String schema) {
        List<String> values = new ArrayList<>();
        schema(schema).path("enum").forEach(value -> values.add(value.asString()));
        assertThat(values).as("values of %s", schema).isNotEmpty();
        return values;
    }

    private static JsonNode schema(String name) {
        return DOCUMENT.at("/components/schemas").path(name);
    }

    private static void assertValid(String what, JsonNode schema, String json) {
        assertThat(schema.isMissingNode())
                .as("the contract has no schema for the %s", what)
                .isFalse();
        ObjectNode whole = JSON.createObjectNode();
        whole.putArray("allOf").add(schema);
        // The schemas refer to each other by their place in the document.
        whole.set("components", DOCUMENT.get("components"));
        assertThat(EventSchemas.problems(whole, JSON.readTree(json)))
                .as("%s: %s", what, json)
                .isEmpty();
    }

    private static Set<String> queryParameters(JsonNode operation) {
        Set<String> names = new TreeSet<>();
        for (JsonNode parameter : operation.path("parameters")) {
            if (parameter.path("in").asString().equals("query")) {
                names.add(parameter.path("name").asString());
            }
        }
        return names;
    }

    private static JsonNode resolve(JsonNode node) {
        return node.has("$ref") ? DOCUMENT.at(node.get("$ref").asString().substring(1)) : node;
    }

    private static JsonNode read() {
        try (InputStream file = DashboardContract.class.getResourceAsStream("/openapi.yaml")) {
            if (file == null) {
                throw new IllegalStateException("openapi.yaml isn't among the test resources, see build.gradle.kts");
            }
            return new YAMLMapper().readTree(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
