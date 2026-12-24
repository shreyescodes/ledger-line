package dev.ledgerline.common.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs webhooks and checks the signature (ADR-0022): HMAC-SHA256 over {@code <unix time>.<body>},
 * sent as {@code t=<unix time>,v1=<hex>}. The time is signed too, so an attacker who recorded a
 * webhook can't send it again later with a new time.
 *
 * <p>Always give it the bytes that came over the wire. Parsing the JSON and writing it again can
 * change them.
 */
public final class WebhookSignature {

    public static final String HEADER = "Webhook-Signature";

    private static final int MIN_SECRET_LENGTH = 32;
    private static final String ALGORITHM = "HmacSHA256";

    private WebhookSignature() {}

    /** What {@link #verify} found. Only {@code VALID} means the sender knows the secret. */
    public enum Verdict {
        VALID,
        /** There is no signature, or it can't be read. */
        MALFORMED,
        /** Nobody who knows the secret signed this body. */
        FORGED,
        /** Genuine, but signed too long ago, or in the future. */
        OUTSIDE_TOLERANCE
    }

    /** The header's value for a body that is sent now. */
    public static String sign(String secret, Instant at, byte[] body) {
        long time = at.getEpochSecond();
        return "t=" + time + ",v1=" + HexFormat.of().formatHex(hmac(secret, time, body));
    }

    /**
     * Checks a signature.
     *
     * @param secrets the current secret, and the previous one while it is being replaced
     * @param tolerance how far the signed time may be from {@code now}
     */
    public static Verdict verify(
            String header, byte[] body, Collection<String> secrets, Instant now, Duration tolerance) {
        Parsed parsed = Parsed.of(header);
        if (parsed == null) {
            return Verdict.MALFORMED;
        }
        boolean genuine = false;
        for (String secret : secrets) {
            byte[] expected = hmac(secret, parsed.time(), body);
            for (byte[] signature : parsed.signatures()) {
                // Takes equally long wherever the difference is, so timing gives nothing away.
                genuine |= MessageDigest.isEqual(expected, signature);
            }
        }
        if (!genuine) {
            return Verdict.FORGED;
        }
        long age = Math.abs(now.getEpochSecond() - parsed.time());
        return age <= tolerance.toSeconds() ? Verdict.VALID : Verdict.OUTSIDE_TOLERANCE;
    }

    /** Refuses a secret that is short enough to be guessed. Call it at startup, not at the first webhook. */
    public static void requireUsable(String secret) {
        if (secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException("a webhook secret needs at least " + MIN_SECRET_LENGTH + " characters");
        }
    }

    private static byte[] hmac(String secret, long time, byte[] body) {
        requireUsable(secret);
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            mac.update((time + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("every Java platform must provide " + ALGORITHM, e);
        }
    }

    /** A header in parts. There can be several signatures while the sender replaces its secret. */
    private record Parsed(long time, List<byte[]> signatures) {

        /** Null if it isn't a signature header. */
        static Parsed of(String header) {
            if (header == null) {
                return null;
            }
            Long time = null;
            List<byte[]> signatures = new ArrayList<>();
            try {
                for (String part : header.split(",", -1)) {
                    if (part.startsWith("t=")) {
                        time = Long.valueOf(part.substring(2));
                    } else if (part.startsWith("v1=")) {
                        signatures.add(HexFormat.of().parseHex(part, 3, part.length()));
                    }
                }
            } catch (IllegalArgumentException e) {
                return null;
            }
            return time == null || signatures.isEmpty() ? null : new Parsed(time, signatures);
        }
    }
}
