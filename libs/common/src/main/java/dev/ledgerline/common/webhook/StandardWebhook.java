package dev.ledgerline.common.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signatures as <a href="https://www.standardwebhooks.com">Standard Webhooks</a> defines them, for the
 * webhooks we send to merchants (ADR-0035). Receivers can check them with a library for their language.
 * What the PSP sends to us looks different, see {@link WebhookSignature}.
 *
 * <p>Signed is {@code <id>.<unix time>.<body>}, with HMAC-SHA256.
 */
public final class StandardWebhook {

    /** Names the webhook. The same each time it is sent, so receivers can recognise a repeat. */
    public static final String ID = "webhook-id";

    /** When this attempt was sent, in seconds since 1970. */
    public static final String TIMESTAMP = "webhook-timestamp";

    /** One or more signatures with a space between them. */
    public static final String SIGNATURE = "webhook-signature";

    private static final String SECRET_PREFIX = "whsec_";
    private static final String VERSION = "v1,";
    private static final String ALGORITHM = "HmacSHA256";
    private static final int MIN_KEY_BYTES = 24;
    private static final int MAX_KEY_BYTES = 64;

    private StandardWebhook() {}

    /** Writes a key the way merchants get it: {@code whsec_} and then base64. */
    public static String secret(byte[] key) {
        if (key.length < MIN_KEY_BYTES || key.length > MAX_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "a webhook key has " + MIN_KEY_BYTES + " to " + MAX_KEY_BYTES + " bytes, not " + key.length);
        }
        return SECRET_PREFIX + Base64.getEncoder().encodeToString(key);
    }

    /** One signature, such as {@code v1,K5oZ...=}. */
    public static String sign(String secret, String id, Instant at, byte[] body) {
        return VERSION + Base64.getEncoder().encodeToString(hmac(secret, id, Long.toString(at.getEpochSecond()), body));
    }

    /**
     * The receiver's side: whether one of the signatures in the header was made with {@code secret}.
     * A receiver must also refuse a timestamp that is too old.
     */
    public static boolean isGenuine(String signatures, String secret, String id, String timestamp, byte[] body) {
        byte[] expected = (VERSION + Base64.getEncoder().encodeToString(hmac(secret, id, timestamp, body)))
                .getBytes(StandardCharsets.UTF_8);
        boolean genuine = false;
        for (String signature : signatures.split(" ", -1)) {
            // Takes equally long wherever the difference is, so timing gives nothing away.
            genuine |= MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.UTF_8));
        }
        return genuine;
    }

    private static byte[] hmac(String secret, String id, String timestamp, byte[] body) {
        if (!secret.startsWith(SECRET_PREFIX)) {
            throw new IllegalArgumentException("a webhook secret starts with " + SECRET_PREFIX);
        }
        byte[] key = Base64.getDecoder().decode(secret.substring(SECRET_PREFIX.length()));
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
            mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("every Java platform must provide " + ALGORITHM, e);
        }
    }
}
