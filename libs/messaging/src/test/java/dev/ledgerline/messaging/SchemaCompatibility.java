package dev.ledgerline.messaging;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;

/**
 * Compares two minor versions of an event schema (ADR-0018). The rule is strict and simple: within
 * a major version you may only add optional properties and change documentation. That keeps it
 * compatible both ways, so consumers and producers can be deployed in any order and old events can
 * be replayed.
 */
final class SchemaCompatibility {

    private static final Set<String> DOCUMENTATION = Set.of("$id", "title", "description", "$comment", "examples");

    private SchemaCompatibility() {}

    /** Everything in {@code newer} that would break someone; empty if it is compatible. */
    static List<String> breaks(JsonNode older, JsonNode newer) {
        List<String> breaks = new ArrayList<>();
        compare("", older, newer, breaks);
        return breaks;
    }

    private static void compare(String path, JsonNode older, JsonNode newer, List<String> breaks) {
        Set<String> keywords = new TreeSet<>(older.propertyNames());
        keywords.addAll(newer.propertyNames());
        keywords.removeAll(DOCUMENTATION);
        for (String keyword : keywords) {
            JsonNode before = older.path(keyword);
            JsonNode after = newer.path(keyword);
            switch (keyword) {
                case "properties" -> compareProperties(path, before, after, breaks);
                case "items" -> compare(path + "[]", before, after, breaks);
                case "required" -> compareRequired(path, before, after, breaks);
                default -> {
                    if (!before.equals(after)) {
                        breaks.add(name(path) + ": " + keyword + " changed from " + before + " to " + after);
                    }
                }
            }
        }
    }

    private static void compareProperties(String path, JsonNode before, JsonNode after, List<String> breaks) {
        for (String property : before.propertyNames()) {
            String child = path.isEmpty() ? property : path + "." + property;
            if (after.has(property)) {
                compare(child, before.get(property), after.get(property), breaks);
            } else {
                breaks.add(child + ": removed");
            }
        }
    }

    private static void compareRequired(String path, JsonNode before, JsonNode after, List<String> breaks) {
        Set<String> was = names(before);
        Set<String> is = names(after);
        for (String property : is) {
            if (!was.contains(property)) {
                breaks.add(name(path) + ": " + property + " became required, but older events may lack it");
            }
        }
        for (String property : was) {
            if (!is.contains(property)) {
                breaks.add(name(path) + ": " + property + " became optional, but older consumers rely on it");
            }
        }
    }

    private static Set<String> names(JsonNode required) {
        Set<String> names = new TreeSet<>();
        required.forEach(name -> names.add(name.asString()));
        return names;
    }

    private static String name(String path) {
        return path.isEmpty() ? "the event" : path;
    }
}
