package dev.ledgerline.psp.adapter.out.webhook;

import dev.ledgerline.common.webhook.WebhookSignature;
import dev.ledgerline.psp.application.Later;
import dev.ledgerline.psp.application.Webhooks;
import dev.ledgerline.psp.domain.Chargeback;
import dev.ledgerline.psp.domain.PspEvent;
import dev.ledgerline.psp.domain.PspPayment;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends signed webhooks, and tries again until the receiver answers with a 2xx or the attempts are
 * used up. Each attempt gets a new signature, because the receiver rejects old ones.
 */
public final class HttpWebhooks implements Webhooks {

    private static final Logger LOG = LoggerFactory.getLogger(HttpWebhooks.class);
    private static final Duration TIME_LIMIT = Duration.ofSeconds(5);
    private static final Duration MAX_PAUSE = Duration.ofMinutes(1);

    private final HttpClient http;
    private final JsonMapper json;
    private final Later later;
    private final Clock clock;
    private final Target target;

    /**
     * Where webhooks go.
     *
     * @param maxAttempts deliveries tried per event
     * @param firstPause pause after the first failed attempt; it doubles each time
     */
    public record Target(URI url, String secret, int maxAttempts, Duration firstPause) {}

    public HttpWebhooks(HttpClient http, JsonMapper json, Later later, Clock clock, Target target) {
        this.http = http;
        this.json = json;
        this.later = later;
        this.clock = clock;
        this.target = target;
    }

    @Override
    public void send(PspEvent event, Duration delay) {
        byte[] body = json.writeValueAsBytes(Body.of(event));
        later.run(delay, () -> attempt(event, body, 1));
    }

    private void attempt(PspEvent event, byte[] body, int attempt) {
        String failure = deliver(body);
        if (failure == null) {
            LOG.debug("Webhook {} delivered at attempt {}", event.id(), attempt);
        } else if (attempt >= target.maxAttempts()) {
            LOG.warn("Webhook {} given up after {} attempts: {}", event.id(), attempt, failure);
        } else {
            Duration pause = target.firstPause().multipliedBy(1L << Math.min(attempt - 1, 20));
            later.run(pause.compareTo(MAX_PAUSE) < 0 ? pause : MAX_PAUSE, () -> attempt(event, body, attempt + 1));
        }
    }

    /** Returns what went wrong, or null. */
    private String deliver(byte[] body) {
        HttpRequest request = HttpRequest.newBuilder(target.url())
                .timeout(TIME_LIMIT)
                .header("Content-Type", "application/json")
                .header(WebhookSignature.HEADER, WebhookSignature.sign(target.secret(), clock.instant(), body))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        try {
            int status =
                    http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return status / 100 == 2 ? null : "status " + status;
        } catch (IOException e) {
            return e.toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e.toString();
        }
    }

    /** The JSON that goes over the wire. {@code status} is only set for payments, the last two only for chargebacks. */
    record Body(
            UUID id,
            String type,
            Instant occurredAt,
            UUID paymentId,
            String pspRef,
            String status,
            String reason,
            long amount,
            String currency,
            UUID chargebackId,
            Long fee) {

        static Body of(PspEvent event) {
            return switch (event) {
                case PspEvent.PaymentChanged(var id, var at, PspPayment payment, var status, var reason) ->
                    new Body(
                            id,
                            "payment.updated",
                            at,
                            payment.order().paymentId(),
                            payment.pspRef(),
                            status.name(),
                            reason,
                            payment.order().amount().amount(),
                            payment.order().amount().currency().code(),
                            null,
                            null);
                case PspEvent.ChargedBack(var id, var at, Chargeback chargeback) ->
                    new Body(
                            id,
                            "chargeback.created",
                            at,
                            chargeback.paymentId(),
                            chargeback.pspRef(),
                            null,
                            null,
                            chargeback.amount().amount(),
                            chargeback.amount().currency().code(),
                            chargeback.id(),
                            chargeback.fee().amount());
            };
        }
    }
}
