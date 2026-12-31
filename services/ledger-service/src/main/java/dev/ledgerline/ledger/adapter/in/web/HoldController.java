package dev.ledgerline.ledger.adapter.in.web;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.AuthorizeHoldRequest;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.CaptureResponse;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.HoldResponse;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.PostTransactionRequest;
import dev.ledgerline.ledger.adapter.in.web.IdempotentEndpoint.Result;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldId;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.security.CurrentTenant;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Holds: reserve money, then capture or void the reservation (DOMAIN.md §6). */
@RestController
@RequestMapping("/v1/holds")
class HoldController {

    private final HoldService holds;
    private final IdempotentEndpoint idempotent;

    HoldController(HoldService holds, IdempotentEndpoint idempotent) {
        this.holds = holds;
        this.idempotent = idempotent;
    }

    @PostMapping
    ResponseEntity<byte[]> authorize(
            @CurrentTenant UUID tenant, @Valid @RequestBody AuthorizeHoldRequest request, HttpServletRequest http) {
        TenantId tenantId = new TenantId(tenant);
        return idempotent.handle(http, tenantId, request, () -> {
            Hold hold = holds.authorize(
                    tenantId,
                    new AccountId(request.accountId()),
                    Money.of(request.amount(), request.currency()),
                    request.reference(),
                    request.expiresAt());
            return Result.created(target(hold.id()), "/v1/holds/" + hold.id(), HoldResponse.of(hold));
        });
    }

    @GetMapping("/{holdId}")
    HoldResponse hold(@CurrentTenant UUID tenant, @PathVariable UUID holdId) {
        return HoldResponse.of(holds.hold(new TenantId(tenant), new HoldId(holdId)));
    }

    /** Posts the transaction in the body and releases the hold, together or not at all. */
    @PostMapping("/{holdId}/capture")
    ResponseEntity<byte[]> capture(
            @CurrentTenant UUID tenant,
            @PathVariable UUID holdId,
            @Valid @RequestBody PostTransactionRequest request,
            HttpServletRequest http) {
        TenantId tenantId = new TenantId(tenant);
        return idempotent.handle(
                http,
                tenantId,
                request,
                request.creditedAccounts(),
                () -> Result.created(
                        target(new HoldId(holdId)),
                        CaptureResponse.of(holds.capture(new HoldId(holdId), request.toDraft(tenantId)))));
    }

    @PostMapping("/{holdId}/void")
    ResponseEntity<byte[]> voidHold(@CurrentTenant UUID tenant, @PathVariable UUID holdId, HttpServletRequest http) {
        TenantId tenantId = new TenantId(tenant);
        return idempotent.handle(
                http,
                tenantId,
                null,
                () -> Result.ok(
                        target(new HoldId(holdId)), HoldResponse.of(holds.voidHold(tenantId, new HoldId(holdId)))));
    }

    private static String target(HoldId hold) {
        return "hold " + hold;
    }
}
