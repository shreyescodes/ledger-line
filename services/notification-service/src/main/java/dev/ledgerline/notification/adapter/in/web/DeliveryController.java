package dev.ledgerline.notification.adapter.in.web;

import dev.ledgerline.notification.application.DeliveryService;
import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import dev.ledgerline.security.CurrentTenant;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** What was sent to an endpoint, what came back, and sending it again (ADR-0035). */
@RestController
@RequestMapping("/v1/webhook-endpoints/{endpointId}/deliveries")
class DeliveryController {

    private static final int MAX_PAGE = 100;

    private final DeliveryService deliveries;

    DeliveryController(DeliveryService deliveries) {
        this.deliveries = deliveries;
    }

    /**
     * A delivery.
     *
     * @param eventId what the receiver gets as {@code webhook-id}
     * @param lastAnswer the status that came back, or why there was none
     * @param nextAttemptAt null unless it is pending
     */
    record DeliveryResponse(
            UUID id,
            UUID eventId,
            String type,
            String status,
            int attempts,
            String lastAnswer,
            Instant nextAttemptAt,
            Instant createdAt,
            Instant updatedAt) {

        static DeliveryResponse of(WebhookDelivery delivery) {
            return new DeliveryResponse(
                    delivery.id(),
                    delivery.event(),
                    delivery.eventType(),
                    delivery.state().name(),
                    delivery.attempts(),
                    delivery.lastAnswer(),
                    delivery.nextAttemptAt(),
                    delivery.createdAt(),
                    delivery.stateSince());
        }
    }

    record Items<T>(List<T> items) {}

    /** Oldest first. Pass the last id as {@code after} for more. */
    @GetMapping
    Items<DeliveryResponse> deliveries(
            @CurrentTenant UUID tenant,
            @PathVariable UUID endpointId,
            @RequestParam(required = false) State status,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "50") int limit) {
        return new Items<>(deliveries.of(tenant, endpointId, status, after, Math.clamp(limit, 1, MAX_PAGE)).stream()
                .map(DeliveryResponse::of)
                .toList());
    }

    /** Needs no idempotency key: while it is still pending, asking again changes nothing. */
    @PostMapping("/{deliveryId}/send-again")
    @ResponseStatus(HttpStatus.ACCEPTED)
    DeliveryResponse sendAgain(
            @CurrentTenant UUID tenant, @PathVariable UUID endpointId, @PathVariable UUID deliveryId) {
        return DeliveryResponse.of(deliveries.sendAgain(tenant, endpointId, deliveryId));
    }
}
