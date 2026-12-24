package dev.ledgerline.common.idempotency;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A client-chosen key that makes retrying a request safe: same key, same result, one effect
 * (invariant I6). Opaque: 1 to 255 visible ASCII characters, without quotes or backslashes.
 */
public record IdempotencyKey(String value) {

    public static final String HEADER = "Idempotency-Key";

    /** Visible ASCII except the double quote and the backslash. */
    private static final Pattern VALID = Pattern.compile("[!#-\\[\\]-~]{1,255}");

    public IdempotencyKey {
        Objects.requireNonNull(value, "value");
        if (!VALID.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "an idempotency key is 1 to 255 visible ASCII characters without quotes or backslashes");
        }
    }

    /**
     * Reads the header's value. The IETF draft (draft-ietf-httpapi-idempotency-key-header) defines
     * it as a quoted string, while many clients send it bare, so {@code "abc"} and {@code abc} are
     * the same key.
     */
    public static IdempotencyKey fromHeader(String header) {
        String value = Objects.requireNonNull(header, "header").strip();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        return new IdempotencyKey(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
