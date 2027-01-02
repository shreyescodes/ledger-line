package dev.ledgerline.ledger.adapter.in.web;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.AccountResponse;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.InvariantReportResponse;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.OpenAccountRequest;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.PartsRequest;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.PostTransactionRequest;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.StatementResponse;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.TransactionResponse;
import dev.ledgerline.ledger.adapter.in.web.ApiTypes.TransferRequest;
import dev.ledgerline.ledger.adapter.in.web.IdempotentEndpoint.Result;
import dev.ledgerline.ledger.application.InvariantVerifier;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.security.CurrentTenant;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The ledger's internal HTTP API. The tenant comes from the caller's verified token (ADR-0030).
 * Every write needs an {@code Idempotency-Key} header.
 */
@RestController
@RequestMapping("/v1")
class LedgerController {

    private final LedgerService ledger;
    private final InvariantVerifier verifier;
    private final IdempotentEndpoint idempotent;

    LedgerController(LedgerService ledger, InvariantVerifier verifier, IdempotentEndpoint idempotent) {
        this.ledger = ledger;
        this.verifier = verifier;
        this.idempotent = idempotent;
    }

    @PostMapping("/accounts")
    ResponseEntity<byte[]> openAccount(
            @CurrentTenant UUID tenant, @Valid @RequestBody OpenAccountRequest request, HttpServletRequest http) {
        TenantId tenantId = new TenantId(tenant);
        return idempotent.handle(http, tenantId, request, () -> {
            Account account = ledger.openAccount(
                    tenantId, request.type(), CurrencyCode.of(request.currency()), request.holderRef());
            return Result.created(
                    "account " + account.id(),
                    "/v1/accounts/" + account.id(),
                    AccountResponse.of(ledger.account(tenantId, account.id())));
        });
    }

    @GetMapping("/accounts/{accountId}")
    AccountResponse account(@CurrentTenant UUID tenant, @PathVariable UUID accountId) {
        return AccountResponse.of(ledger.account(new TenantId(tenant), new AccountId(accountId)));
    }

    /** Shares a busy merchant's postings among several balances, so payments don't all wait for one (ADR-0048). */
    @PutMapping("/accounts/{accountId}/parts")
    ResponseEntity<byte[]> shareAmongParts(
            @CurrentTenant UUID tenant,
            @PathVariable UUID accountId,
            @Valid @RequestBody PartsRequest request,
            HttpServletRequest http) {
        TenantId tenantId = new TenantId(tenant);
        return idempotent.handle(
                http,
                tenantId,
                request,
                () -> Result.ok(
                        "account " + accountId,
                        AccountResponse.of(
                                ledger.shareAmongParts(tenantId, new AccountId(accountId), request.parts()))));
    }

    /**
     * Finds or opens a system account. A PUT by its natural name is idempotent, so it needs no key. It
     * isn't in the audit log either: whoever asks first gets the only account there can be.
     */
    @PutMapping("/system-accounts/{type}/{currency}")
    AccountResponse systemAccount(
            @CurrentTenant UUID tenant, @PathVariable AccountType type, @PathVariable String currency) {
        TenantId tenantId = new TenantId(tenant);
        Account account = ledger.systemAccount(tenantId, type, CurrencyCode.of(currency));
        return AccountResponse.of(ledger.account(tenantId, account.id()));
    }

    @GetMapping("/accounts/{accountId}/entries")
    StatementResponse statement(
            @CurrentTenant UUID tenant,
            @PathVariable UUID accountId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "50") int limit) {
        return StatementResponse.of(ledger.statement(new TenantId(tenant), new AccountId(accountId), after, limit));
    }

    @PostMapping("/transactions")
    ResponseEntity<byte[]> post(
            @CurrentTenant UUID tenant, @Valid @RequestBody PostTransactionRequest request, HttpServletRequest http) {
        TenantId tenantId = new TenantId(tenant);
        return idempotent.handle(http, tenantId, request, () -> posted(ledger.post(request.toDraft(tenantId))));
    }

    @PostMapping("/transfers")
    ResponseEntity<byte[]> transfer(
            @CurrentTenant UUID tenant, @Valid @RequestBody TransferRequest request, HttpServletRequest http) {
        TenantId tenantId = new TenantId(tenant);
        return idempotent.handle(
                http,
                tenantId,
                request,
                () -> posted(ledger.transfer(
                        tenantId,
                        new AccountId(request.fromAccountId()),
                        new AccountId(request.toAccountId()),
                        Money.of(request.amount(), request.currency()),
                        request.reference())));
    }

    private static Result posted(PostedTransaction transaction) {
        return Result.created("transaction " + transaction.id(), TransactionResponse.of(transaction));
    }

    /** Runs the invariant checks now, for this tenant's books. */
    @GetMapping("/invariants")
    InvariantReportResponse invariants(@CurrentTenant UUID tenant) {
        return InvariantReportResponse.of(verifier.verify(new TenantId(tenant)));
    }
}
