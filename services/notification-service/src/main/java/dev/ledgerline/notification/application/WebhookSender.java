package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.Answer;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

/** Sends webhooks over HTTP. */
@FunctionalInterface
public interface WebhookSender {

    /** Sends it once. Whatever goes wrong is an answer too, not an exception. */
    Answer send(Signed webhook);

    /**
     * A webhook that is ready to go.
     *
     * @param signatures one for each secret in use, with a space between them
     */
    record Signed(URI url, UUID id, Instant at, String signatures, String body) {}
}
