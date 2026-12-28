package dev.ledgerline.notification.adapter.out.crypto;

import dev.ledgerline.common.webhook.StandardWebhook;
import dev.ledgerline.notification.application.WebhookSecrets;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.UUID;
import javax.crypto.KDF;
import javax.crypto.spec.HKDFParameterSpec;

/**
 * Computes each secret from the service's one key (HKDF, RFC 5869), so none has to be stored. Whoever
 * knows one secret learns nothing about the key or the other secrets.
 */
public final class DerivedSecrets implements WebhookSecrets {

    private static final int MIN_KEY_LENGTH = 32;
    private static final int SECRET_BYTES = 32;

    private final byte[] key;

    /** Refuses a key that could be guessed, so the service doesn't even start with one. */
    public DerivedSecrets(String key) {
        if (key.length() < MIN_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "the key for webhook secrets needs at least " + MIN_KEY_LENGTH + " characters");
        }
        this.key = key.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String of(UUID endpoint, int version) {
        byte[] purpose = ("webhook secret " + endpoint + " " + version).getBytes(StandardCharsets.UTF_8);
        try {
            return StandardWebhook.secret(KDF.getInstance("HKDF-SHA256")
                    .deriveData(HKDFParameterSpec.ofExtract().addIKM(key).thenExpand(purpose, SECRET_BYTES)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Java 25 comes with HKDF-SHA256", e);
        }
    }
}
