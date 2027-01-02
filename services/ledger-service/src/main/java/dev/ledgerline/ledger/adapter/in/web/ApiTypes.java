package dev.ledgerline.ledger.adapter.in.web;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.AccountView;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.InvariantReport;
import dev.ledgerline.ledger.application.PostingOptions;
import dev.ledgerline.ledger.application.RecordedTransaction;
import dev.ledgerline.ledger.application.StatementLine;
import dev.ledgerline.ledger.application.StatementPage;
import dev.ledgerline.ledger.application.TransactionPage;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldStatus;
import dev.ledgerline.ledger.domain.InvalidTransactionException;
import dev.ledgerline.ledger.domain.PostedEntry;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.Side;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionId;
import dev.ledgerline.ledger.domain.TransactionType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Request and response bodies of the ledger API. Amounts are integers in minor units, capped well
 * below 2^53 so JavaScript clients read them exactly (ADR-0002).
 */
final class ApiTypes {

    static final long MAX_AMOUNT = 1_000_000_000_000L;
    static final String CURRENCY = "[A-Z]{3}";
    /** Opaque ids only: letters, digits, '-' and '_', so names and phone numbers can't slip in (I11). */
    static final String OPAQUE_REF = "[A-Za-z0-9_-]{1,64}";

    private ApiTypes() {}

    record OpenAccountRequest(
            @NotNull AccountType type,
            @NotNull @Pattern(regexp = CURRENCY) String currency,
            @Pattern(regexp = OPAQUE_REF) String holderRef) {}

    record PartsRequest(
            @Min(1) @Max(PostingOptions.MAX_PARTS) int parts) {}

    /** {@code parts} is empty, except for an account that shares its postings (ADR-0047, ADR-0048). */
    record AccountResponse(
            UUID id,
            AccountType type,
            String currency,
            String holderRef,
            long ledgerBalance,
            long heldBalance,
            long availableBalance,
            long version,
            Instant createdAt,
            List<UUID> parts) {

        static AccountResponse of(AccountView view) {
            return new AccountResponse(
                    view.account().id().value(),
                    view.account().type(),
                    view.account().currency().code(),
                    view.account().holderRef(),
                    view.balance().ledger().amount(),
                    view.balance().held(),
                    view.balance().available().amount(),
                    view.balance().version(),
                    view.account().createdAt(),
                    view.parts().stream().map(AccountId::value).toList());
        }
    }

    record EntryRequest(
            @NotNull UUID accountId,
            @NotNull Side side,
            @Positive @Max(MAX_AMOUNT) long amount,
            @NotNull @Pattern(regexp = CURRENCY) String currency) {}

    record PostTransactionRequest(
            @NotNull TransactionType type,
            @Size(max = 128) String reference,
            @NotNull @Size(min = 2, max = 50) List<@Valid @NotNull EntryRequest> entries) {

        TransactionDraft toDraft(TenantId tenant) {
            if (type == TransactionType.CONSOLIDATION) {
                throw new InvalidTransactionException("only the ledger itself posts a " + type);
            }
            return new TransactionDraft(
                    tenant,
                    type,
                    reference,
                    entries.stream()
                            .map(entry -> new EntryDraft(
                                    new AccountId(entry.accountId()),
                                    entry.side(),
                                    Money.of(entry.amount(), entry.currency())))
                            .toList());
        }
    }

    record TransferRequest(
            @NotNull UUID fromAccountId,
            @NotNull UUID toAccountId,
            @Positive @Max(MAX_AMOUNT) long amount,
            @NotNull @Pattern(regexp = CURRENCY) String currency,
            @Size(max = 128) String reference) {}

    /** {@code expiresAt} is optional. Leave it out for a payment the PSP may have seen (I15). */
    record AuthorizeHoldRequest(
            @NotNull UUID accountId,
            @Positive @Max(MAX_AMOUNT) long amount,
            @NotNull @Pattern(regexp = CURRENCY) String currency,
            @Pattern(regexp = OPAQUE_REF) String reference,
            Instant expiresAt) {}

    /** {@code transactionId} is the capturing transaction; null unless the hold is CAPTURED. */
    record HoldResponse(
            UUID id,
            UUID accountId,
            long amount,
            String currency,
            HoldStatus status,
            String reference,
            Instant createdAt,
            Instant expiresAt,
            Instant resolvedAt,
            UUID transactionId) {

        static HoldResponse of(Hold hold) {
            return new HoldResponse(
                    hold.id().value(),
                    hold.accountId().value(),
                    hold.amount().amount(),
                    hold.amount().currency().code(),
                    hold.status(),
                    hold.reference(),
                    hold.createdAt(),
                    hold.expiresAt(),
                    hold.resolvedAt(),
                    hold.capturedBy() == null ? null : hold.capturedBy().value());
        }
    }

    record CaptureResponse(HoldResponse hold, TransactionResponse transaction) {

        static CaptureResponse of(HoldService.Capture capture) {
            return new CaptureResponse(HoldResponse.of(capture.hold()), TransactionResponse.of(capture.transaction()));
        }
    }

    record EntryResponse(UUID id, UUID accountId, Side side, long amount, String currency, long accountSeq) {}

    record TransactionResponse(
            UUID id, TransactionType type, String reference, Instant recordedAt, List<EntryResponse> entries) {

        static TransactionResponse of(PostedTransaction posted) {
            List<EntryResponse> entries =
                    posted.entries().stream().map(TransactionResponse::entry).toList();
            return new TransactionResponse(
                    posted.id().value(), posted.type(), posted.reference(), posted.recordedAt(), entries);
        }

        private static EntryResponse entry(PostedEntry entry) {
            return new EntryResponse(
                    entry.id().value(),
                    entry.account().value(),
                    entry.side(),
                    entry.amount().amount(),
                    entry.amount().currency().code(),
                    entry.accountSeq());
        }
    }

    record StatementLineResponse(
            UUID entryId,
            UUID transactionId,
            TransactionType transactionType,
            String reference,
            Instant recordedAt,
            Side side,
            long amount,
            String currency,
            long accountSeq) {

        static StatementLineResponse of(StatementLine line) {
            return new StatementLineResponse(
                    line.entryId().value(),
                    line.transactionId().value(),
                    line.transactionType(),
                    line.reference(),
                    line.recordedAt(),
                    line.side(),
                    line.amount().amount(),
                    line.amount().currency().code(),
                    line.accountSeq());
        }
    }

    /** {@code nextCursor} is null on the last page; otherwise pass it back as {@code after}. */
    record StatementResponse(List<StatementLineResponse> items, Long nextCursor) {

        static StatementResponse of(StatementPage page) {
            Long next = page.nextCursor().isPresent() ? page.nextCursor().getAsLong() : null;
            return new StatementResponse(
                    page.lines().stream().map(StatementLineResponse::of).toList(), next);
        }
    }

    /** A transaction found by a search. {@code accountType} spares the reader a look at each account. */
    record RecordedTransactionResponse(
            UUID id, TransactionType type, String reference, Instant recordedAt, List<RecordedEntry> entries) {

        record RecordedEntry(UUID accountId, AccountType accountType, Side side, long amount, String currency) {}

        static RecordedTransactionResponse of(RecordedTransaction transaction) {
            return new RecordedTransactionResponse(
                    transaction.id().value(),
                    transaction.type(),
                    transaction.reference(),
                    transaction.recordedAt(),
                    transaction.entries().stream()
                            .map(entry -> new RecordedEntry(
                                    entry.account().value(),
                                    entry.accountType(),
                                    entry.side(),
                                    entry.amount().amount(),
                                    entry.amount().currency().code()))
                            .toList());
        }
    }

    /** {@code nextCursor} is null on the last page; otherwise pass it back as {@code after}. */
    record TransactionsResponse(List<RecordedTransactionResponse> items, UUID nextCursor) {

        static TransactionsResponse of(TransactionPage page) {
            return new TransactionsResponse(
                    page.transactions().stream()
                            .map(RecordedTransactionResponse::of)
                            .toList(),
                    page.nextCursor().map(TransactionId::value).orElse(null));
        }
    }

    record InvariantReportResponse(Instant checkedAt, boolean ok, Map<String, Long> violations) {

        static InvariantReportResponse of(InvariantReport report) {
            return new InvariantReportResponse(report.checkedAt(), report.ok(), report.violations());
        }
    }
}
