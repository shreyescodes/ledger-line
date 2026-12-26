package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.SettlementService;
import dev.ledgerline.payment.application.SettlementService.Finding;
import dev.ledgerline.payment.application.SettlementService.Outcome;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.TenantId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** For reconciliation-service: what the settlement files say, and which payments still wait for that. */
@RestController
@RequestMapping("/v1/payments")
class SettlementController {

    private static final String TENANT_HEADER = "X-Tenant-Id";
    private static final int MAX_PAGE = 500;

    private final SettlementService settlements;

    SettlementController(SettlementService settlements) {
        this.settlements = settlements;
    }

    enum FindingKind {
        SETTLED,
        NOT_YET,
        NEVER
    }

    /** {@code pspRef}, {@code amount} and {@code currency} come from the file's line, so only with SETTLED. */
    record FindingRequest(
            @NotNull FindingKind finding,
            String pspRef,
            @Positive Long amount,
            @Pattern(regexp = "[A-Z]{3}") String currency) {

        Finding toFinding() {
            return switch (finding) {
                case SETTLED -> {
                    if (pspRef == null || amount == null || currency == null) {
                        throw new IllegalArgumentException("SETTLED needs the line's pspRef, amount and currency");
                    }
                    yield new Finding.Settled(pspRef, Money.of(amount, currency));
                }
                case NOT_YET -> new Finding.NotYet();
                case NEVER -> new Finding.Never();
            };
        }
    }

    record Standing(UUID id, PaymentState status, UUID ledgerTransactionId, boolean changed) {

        static Standing of(Payment payment, boolean changed) {
            return new Standing(payment.id().value(), payment.state(), payment.transactionId(), changed);
        }
    }

    record Unresolved(UUID id, Instant createdAt, Instant validUntil) {}

    record Items<T>(List<T> items) {}

    /** Idempotent, so it needs no key: the same finding again changes nothing. */
    @PutMapping("/{paymentId}/settlement")
    Standing settlement(
            @RequestHeader(TENANT_HEADER) UUID tenant,
            @PathVariable UUID paymentId,
            @Valid @RequestBody FindingRequest request) {
        Outcome outcome = settlements.apply(new TenantId(tenant), new PaymentId(paymentId), request.toFinding());
        return Standing.of(outcome.payment(), outcome.changed());
    }

    @GetMapping(params = "pspRef")
    Items<Standing> withPspRef(@RequestHeader(TENANT_HEADER) UUID tenant, @RequestParam String pspRef) {
        return new Items<>(settlements.withPspRef(new TenantId(tenant), pspRef).stream()
                .map(payment -> Standing.of(payment, false))
                .toList());
    }

    /** Payments the PSP never told us about, by id. Pass the last id as {@code after} for more. */
    @GetMapping("/unresolved")
    Items<Unresolved> unresolved(
            @RequestHeader(TENANT_HEADER) UUID tenant,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "100") int limit) {
        PaymentId cursor = after == null ? null : new PaymentId(after);
        return new Items<>(settlements.unresolved(new TenantId(tenant), cursor, Math.clamp(limit, 1, MAX_PAGE)).stream()
                .map(payment ->
                        new Unresolved(payment.id().value(), payment.terms().createdAt(), payment.validUntil()))
                .toList());
    }
}
