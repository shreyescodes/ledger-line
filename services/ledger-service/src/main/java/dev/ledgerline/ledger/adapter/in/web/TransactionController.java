package dev.ledgerline.ledger.adapter.in.web;

import dev.ledgerline.ledger.adapter.in.web.ApiTypes.TransactionsResponse;
import dev.ledgerline.ledger.application.TransactionPage;
import dev.ledgerline.ledger.application.TransactionQuery;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionId;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Searches in the books, for reconciliation (ADR-0024). */
@RestController
@RequestMapping("/v1/transactions")
class TransactionController {

    private final TransactionQuery transactions;

    TransactionController(TransactionQuery transactions) {
        this.transactions = transactions;
    }

    /** What was recorded from {@code recordedFrom} up to, but not including, {@code recordedBefore}. */
    @GetMapping(params = {"recordedFrom", "recordedBefore"})
    TransactionsResponse recorded(
            @RequestHeader(LedgerController.TENANT_HEADER) UUID tenant,
            @RequestParam Instant recordedFrom,
            @RequestParam Instant recordedBefore,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "100") int limit) {
        TransactionId cursor = after == null ? null : new TransactionId(after);
        return TransactionsResponse.of(transactions.recorded(
                new TenantId(tenant),
                recordedFrom,
                recordedBefore,
                cursor,
                Math.clamp(limit, 1, TransactionQuery.MAX_PAGE)));
    }

    @GetMapping(params = "reference")
    TransactionsResponse withReference(
            @RequestHeader(LedgerController.TENANT_HEADER) UUID tenant, @RequestParam String reference) {
        return TransactionsResponse.of(
                new TransactionPage(transactions.withReference(new TenantId(tenant), reference), Optional.empty()));
    }
}
