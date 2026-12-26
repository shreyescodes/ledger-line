package dev.ledgerline.reconciliation.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.DayStore.Day;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.ItemType;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.Resolution;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.SettlementBreak.Decision;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import dev.ledgerline.reconciliation.domain.SystemAccount;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Requests and responses of the API. */
final class ApiTypes {

    private static final String CURRENCY = "[A-Z]{3}";
    private static final int MAX_NOTE = 1000;

    private ApiTypes() {}

    record Amount(long amount, String currency) {

        static Amount of(Money money) {
            return new Amount(money.amount(), money.currency().code());
        }
    }

    record DayResponse(
            LocalDate date,
            DayStore.State status,
            Instant startedAt,
            Instant finishedAt,
            String failure,
            Integer lines,
            Integer unresolvedPayments) {

        static DayResponse of(Day day) {
            return new DayResponse(
                    day.date(),
                    day.state(),
                    day.startedAt(),
                    day.finishedAt(),
                    day.failure(),
                    day.file() == null ? null : day.file().lines(),
                    day.unresolvedPayments());
        }
    }

    record DaysResponse(List<DayResponse> items) {}

    record TotalResponse(
            String currency,
            long opening,
            long booked,
            long settled,
            long parked,
            long closing,
            UUID settlementTransactionId) {

        static TotalResponse of(ReportStore.Total total) {
            return new TotalResponse(
                    total.currency().code(),
                    total.opening(),
                    total.booked(),
                    total.settled(),
                    total.parked(),
                    total.closing(),
                    total.settlement());
        }
    }

    /** What came out of a day. Every reason is there, with zero if nothing of the kind was found. */
    record ReportResponse(
            DayResponse day, int matched, Map<Reason, Integer> breaks, int openBreaks, List<TotalResponse> totals) {

        static ReportResponse of(Day day, ReportStore.Result result) {
            Map<Reason, Integer> breaks = new TreeMap<>();
            for (Reason reason : Reason.values()) {
                breaks.put(reason, result.breaks().getOrDefault(reason, 0));
            }
            return new ReportResponse(
                    DayResponse.of(day),
                    result.matched(),
                    breaks,
                    result.openBreaks(),
                    result.totals().stream().map(TotalResponse::of).toList());
        }
    }

    record LineResponse(
            LocalDate date, int number, String pspRef, UUID paymentId, ItemType type, long amount, String currency) {

        static LineResponse of(SettlementLine line) {
            return line == null
                    ? null
                    : new LineResponse(
                            line.day(),
                            line.number(),
                            line.pspRef(),
                            line.paymentId(),
                            line.type(),
                            line.amount().amount(),
                            line.amount().currency().code());
        }
    }

    record BookResponse(
            UUID transactionId, String reference, ItemType type, long amount, String currency, Instant recordedAt) {

        static BookResponse of(BookItem book) {
            return book == null
                    ? null
                    : new BookResponse(
                            book.transactionId(),
                            book.reference(),
                            book.type(),
                            book.amount().amount(),
                            book.amount().currency().code(),
                            book.recordedAt());
        }
    }

    record ResolutionResponse(String resolution, String by, String note, Instant at) {

        static ResolutionResponse of(Decision decision) {
            return decision == null
                    ? null
                    : new ResolutionResponse(decision.resolution(), decision.by(), decision.note(), decision.at());
        }
    }

    record EventResponse(Instant at, String actor, BreakEvent.Kind kind, Reason reason, String note) {

        static EventResponse of(BreakEvent event) {
            return new EventResponse(event.at(), event.actor(), event.kind(), event.reason(), event.note());
        }
    }

    /**
     * A break.
     *
     * @param parked what it holds in SUSPENSE; positive if the PSP paid too little
     * @param history null in lists
     */
    record BreakResponse(
            UUID id,
            LocalDate date,
            Reason reason,
            SettlementBreak.State status,
            LineResponse line,
            BookResponse transaction,
            List<Amount> parked,
            String explanation,
            UUID relatedBreakId,
            Instant openedAt,
            ResolutionResponse resolution,
            List<EventResponse> history) {

        static BreakResponse of(SettlementBreak found, List<BreakEvent> history) {
            return new BreakResponse(
                    found.id(),
                    found.day(),
                    found.reason(),
                    found.state(),
                    LineResponse.of(found.line()),
                    BookResponse.of(found.book()),
                    found.parked().stream().map(Amount::of).toList(),
                    found.explanation(),
                    found.related(),
                    found.openedAt(),
                    ResolutionResponse.of(found.decision()),
                    history == null
                            ? null
                            : history.stream().map(EventResponse::of).toList());
        }
    }

    record BreaksResponse(List<BreakResponse> items, UUID nextCursor) {}

    record NoteRequest(@NotBlank @Size(max = MAX_NOTE) String note) {}

    /** What to do about a break, and why. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "action")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = MoveRequest.class, name = "MOVE"),
        @JsonSubTypes.Type(value = OffsetRequest.class, name = "OFFSET"),
        @JsonSubTypes.Type(value = CorrectRequest.class, name = "CORRECT"),
        @JsonSubTypes.Type(value = AcceptRequest.class, name = "ACCEPT")
    })
    sealed interface ResolutionRequest {

        String note();

        Resolution toResolution();
    }

    /** Moves what is parked, each currency to an account or to WRITE_OFF. */
    record MoveRequest(
            @NotEmpty @Size(max = 10) List<@Valid @NotNull Destination> destinations,
            @NotBlank @Size(max = MAX_NOTE) String note)
            implements ResolutionRequest {

        /**
         * Where one currency goes: to an account, or to WRITE_OFF.
         *
         * @param writeOff may be left out; not a {@code boolean}, because Jackson refuses to make up a
         *     value for a missing primitive
         */
        record Destination(
                @NotNull @Pattern(regexp = CURRENCY) String currency, UUID accountId, Boolean writeOff) {

            Resolution.Move.Destination toDomain() {
                boolean isWriteOff = Boolean.TRUE.equals(writeOff);
                if (isWriteOff == (accountId != null)) {
                    throw new IllegalArgumentException("a destination is either an accountId or writeOff: true");
                }
                AccountRef account =
                        isWriteOff ? new AccountRef.Own(SystemAccount.WRITE_OFF) : new AccountRef.ById(accountId);
                return new Resolution.Move.Destination(CurrencyCode.of(currency), account);
            }
        }

        @Override
        public Resolution toResolution() {
            return new Resolution.Move(
                    destinations.stream().map(Destination::toDomain).toList());
        }
    }

    /** Two breaks that cancel each other out. */
    record OffsetRequest(
            @NotNull UUID otherBreakId,
            @NotBlank @Size(max = MAX_NOTE) String note) implements ResolutionRequest {

        @Override
        public Resolution toResolution() {
            return new Resolution.Offset(otherBreakId);
        }
    }

    /** Nothing is parked, but the books need a correction. */
    record CorrectRequest(
            @NotNull UUID debitAccountId,
            @NotNull UUID creditAccountId,
            @Positive long amount,
            @NotNull @Pattern(regexp = CURRENCY) String currency,
            @NotBlank @Size(max = MAX_NOTE) String note)
            implements ResolutionRequest {

        @Override
        public Resolution toResolution() {
            return new Resolution.Correct(debitAccountId, creditAccountId, Money.of(amount, currency));
        }
    }

    /** Nothing is parked, and nothing has to change. */
    record AcceptRequest(@NotBlank @Size(max = MAX_NOTE) String note) implements ResolutionRequest {

        @Override
        public Resolution toResolution() {
            return new Resolution.Accept();
        }
    }
}
