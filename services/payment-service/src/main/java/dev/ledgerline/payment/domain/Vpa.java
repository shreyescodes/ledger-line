package dev.ledgerline.payment.domain;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A virtual payment address such as {@code alice@acme}. Upper and lower case mean the same.
 *
 * <p>It can be somebody's phone number, so it is personal data. That is why neither {@link #toString}
 * nor an error message shows it: it can't get into a log by accident.
 */
public record Vpa(String value) {

    private static final Pattern SHAPE =
            Pattern.compile("[a-z0-9][a-z0-9._-]{1,63}@[a-z][a-z0-9]{1,31}", Pattern.CASE_INSENSITIVE);

    public Vpa {
        if (value == null || !SHAPE.matcher(value).matches()) {
            throw new IllegalArgumentException("a payment address looks like name@handle");
        }
        value = value.toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return "***" + value.substring(value.indexOf('@'));
    }
}
