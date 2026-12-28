package dev.ledgerline.notification.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.ledgerline.notification.application.EndpointService;
import dev.ledgerline.notification.application.EndpointService.WithSecret;
import dev.ledgerline.notification.domain.WebhookEndpoint;
import dev.ledgerline.security.CurrentTenant;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Where merchants want to hear about their payments (ADR-0035). */
@RestController
@RequestMapping("/v1/webhook-endpoints")
class EndpointController {

    private final EndpointService endpoints;

    EndpointController(EndpointService endpoints) {
        this.endpoints = endpoints;
    }

    record RegisterRequest(
            @NotNull UUID accountId,
            @NotNull @Size(max = 2048) String url) {}

    /**
     * An endpoint.
     *
     * @param secret only in the answers that hand out a new one
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record EndpointResponse(
            UUID id, UUID accountId, URI url, String status, Instant createdAt, Instant updatedAt, String secret) {

        static EndpointResponse of(WebhookEndpoint endpoint) {
            return of(endpoint, null);
        }

        static EndpointResponse of(WithSecret created) {
            return of(created.endpoint(), created.secret());
        }

        private static EndpointResponse of(WebhookEndpoint endpoint, String secret) {
            return new EndpointResponse(
                    endpoint.id(),
                    endpoint.account(),
                    endpoint.url(),
                    endpoint.state().name(),
                    endpoint.createdAt(),
                    endpoint.stateSince(),
                    secret);
        }

        /** Not the generated one, which would print the secret. */
        @Override
        public String toString() {
            return "EndpointResponse[" + id + "]";
        }
    }

    record Items<T>(List<T> items) {}

    /**
     * Needs no idempotency key: a repeat gets 409 and doesn't make webhooks arrive twice. If the
     * first answer was lost, and the secret with it, the merchant asks for a new secret.
     */
    @PostMapping
    ResponseEntity<EndpointResponse> register(@CurrentTenant UUID tenant, @Valid @RequestBody RegisterRequest request) {
        EndpointResponse body =
                EndpointResponse.of(endpoints.register(tenant, request.accountId(), URI.create(request.url())));
        return ResponseEntity.created(URI.create("/v1/webhook-endpoints/" + body.id()))
                .body(body);
    }

    @GetMapping("/{endpointId}")
    EndpointResponse endpoint(@CurrentTenant UUID tenant, @PathVariable UUID endpointId) {
        return EndpointResponse.of(endpoints.view(tenant, endpointId));
    }

    @GetMapping
    Items<EndpointResponse> ofAccount(@CurrentTenant UUID tenant, @RequestParam UUID accountId) {
        return new Items<>(endpoints.of(tenant, accountId).stream()
                .map(EndpointResponse::of)
                .toList());
    }

    @DeleteMapping("/{endpointId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@CurrentTenant UUID tenant, @PathVariable UUID endpointId) {
        endpoints.remove(tenant, endpointId);
    }

    @PostMapping("/{endpointId}/enable")
    EndpointResponse enable(@CurrentTenant UUID tenant, @PathVariable UUID endpointId) {
        return EndpointResponse.of(endpoints.enable(tenant, endpointId));
    }

    @PostMapping("/{endpointId}/secret")
    EndpointResponse newSecret(@CurrentTenant UUID tenant, @PathVariable UUID endpointId) {
        return EndpointResponse.of(endpoints.newSecret(tenant, endpointId));
    }
}
