package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.payment.application.AddressService;
import dev.ledgerline.payment.application.AddressService.Registration;
import dev.ledgerline.payment.domain.PaymentAddress;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.payment.domain.Vpa;
import dev.ledgerline.security.CurrentTenant;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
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

/**
 * Payment addresses such as {@code alice@acme}. URLs contain their ids only: proxies and servers
 * write URLs to their logs, and an address is personal data (ADR-0033).
 */
@RestController
@RequestMapping("/v1/payment-addresses")
class AddressController {

    private final AddressService addresses;

    AddressController(AddressService addresses) {
        this.addresses = addresses;
    }

    record RegisterRequest(@NotNull String address, @NotNull UUID accountId) {}

    record AddressResponse(UUID id, String address, UUID accountId, Instant createdAt) {

        static AddressResponse of(PaymentAddress address) {
            return new AddressResponse(address.id(), address.vpa().value(), address.account(), address.createdAt());
        }
    }

    record Items<T>(List<T> items) {}

    /** Answers 201 for a new address, and 200 if the account had it already. */
    @PostMapping
    ResponseEntity<AddressResponse> register(@CurrentTenant UUID tenant, @Valid @RequestBody RegisterRequest request) {
        Registration registration =
                addresses.register(new TenantId(tenant), new Vpa(request.address()), request.accountId());
        AddressResponse body = AddressResponse.of(registration.address());
        return registration.created()
                ? ResponseEntity.created(URI.create("/v1/payment-addresses/" + body.id()))
                        .body(body)
                : ResponseEntity.ok(body);
    }

    @GetMapping("/{addressId}")
    AddressResponse address(@CurrentTenant UUID tenant, @PathVariable UUID addressId) {
        return AddressResponse.of(addresses.view(new TenantId(tenant), addressId));
    }

    @GetMapping
    Items<AddressResponse> ofAccount(@CurrentTenant UUID tenant, @RequestParam UUID accountId) {
        return new Items<>(addresses.of(new TenantId(tenant), accountId).stream()
                .map(AddressResponse::of)
                .toList());
    }

    @DeleteMapping("/{addressId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(@CurrentTenant UUID tenant, @PathVariable UUID addressId) {
        addresses.release(new TenantId(tenant), addressId);
    }
}
