package dev.ledgerline.psp.adapter.in.web;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.psp.application.Settlements;
import dev.ledgerline.psp.domain.Behaviour;
import dev.ledgerline.psp.domain.Chargeback;
import dev.ledgerline.psp.domain.Discrepancy;
import dev.ledgerline.psp.domain.LineType;
import dev.ledgerline.psp.domain.PaymentKind;
import dev.ledgerline.psp.domain.PaymentOrder;
import dev.ledgerline.psp.domain.PaymentStatus;
import dev.ledgerline.psp.domain.PspPayment;
import dev.ledgerline.psp.domain.SettlementLine;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class ApiTypes {

    private ApiTypes() {}

    record SubmitRequest(
            @NotNull UUID account,
            @NotNull UUID paymentId,
            @NotNull PaymentKind kind,
            @Positive long amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @NotNull Instant validUntil) {

        PaymentOrder toOrder() {
            return new PaymentOrder(account, paymentId, kind, Money.of(amount, currency), validUntil);
        }
    }

    record PaymentResponse(
            UUID account,
            UUID paymentId,
            String pspRef,
            PaymentKind kind,
            PaymentStatus status,
            String reason,
            long amount,
            String currency,
            Instant createdAt,
            Instant updatedAt) {

        static PaymentResponse of(PspPayment payment) {
            return new PaymentResponse(
                    payment.order().account(),
                    payment.order().paymentId(),
                    payment.pspRef(),
                    payment.order().kind(),
                    payment.status(),
                    payment.reason(),
                    payment.order().amount().amount(),
                    payment.order().amount().currency().code(),
                    payment.createdAt(),
                    payment.updatedAt());
        }
    }

    /** A 404 can also come from a wrong URL, so the body says that it is the payment that's missing. */
    record ErrorResponse(String code) {

        static final ErrorResponse NOT_FOUND = new ErrorResponse("PAYMENT_NOT_FOUND");
        static final ErrorResponse CONFLICT = new ErrorResponse("PAYMENT_ID_REUSED");
        static final ErrorResponse SETTLEMENT_NOT_READY = new ErrorResponse("SETTLEMENT_NOT_READY");
        static final ErrorResponse UNAVAILABLE = new ErrorResponse("PSP_ERROR");
    }

    /** Leave a field out for its normal value, so {@code {}} means: behave. */
    record BehaviourRequest(
            Behaviour.Outcome outcome,
            @PositiveOrZero Long processingMillis,
            @PositiveOrZero Long latencyMillis,
            Behaviour.Fault fault,
            @Min(1) @Max(100) Integer faultPercent,
            @Positive Integer faultTimes,
            Behaviour.Fault statusFault,
            Behaviour.Webhooks webhooks,
            @PositiveOrZero Long webhookDelayMillis) {

        Behaviour toBehaviour() {
            Behaviour normal = Behaviour.NORMAL;
            return new Behaviour(
                    outcome == null ? normal.outcome() : outcome,
                    millis(processingMillis),
                    millis(latencyMillis),
                    fault == null ? normal.fault() : fault,
                    faultPercent == null ? normal.faultPercent() : faultPercent,
                    faultTimes,
                    statusFault == null ? normal.statusFault() : statusFault,
                    webhooks == null ? normal.webhooks() : webhooks,
                    millis(webhookDelayMillis));
        }

        static BehaviourRequest of(Behaviour behaviour) {
            return new BehaviourRequest(
                    behaviour.outcome(),
                    behaviour.processingTime().toMillis(),
                    behaviour.latency().toMillis(),
                    behaviour.fault(),
                    behaviour.faultPercent(),
                    behaviour.faultTimes(),
                    behaviour.statusFault(),
                    behaviour.webhooks(),
                    behaviour.webhookDelay().toMillis());
        }

        private static Duration millis(Long value) {
            return value == null ? Duration.ZERO : Duration.ofMillis(value);
        }
    }

    /** Accounts that can fetch a file for this day. */
    record SettlementAccounts(LocalDate date, List<UUID> accounts) {}

    /** Only {@code reason} is needed; see {@link Discrepancy} for what the rest means. */
    record DiscrepancyRequest(
            @NotNull Discrepancy.Reason reason,
            UUID paymentId,
            LineType type,
            @Positive Long amount,
            @Pattern(regexp = "[A-Z]{3}") String currency) {

        Discrepancy toDiscrepancy() {
            return new Discrepancy(
                    reason, paymentId, type, amount, currency == null ? null : CurrencyCode.of(currency));
        }
    }

    record SettlementRequest(
            @NotNull UUID account, @NotNull LocalDate date, List<@Valid @NotNull DiscrepancyRequest> discrepancies) {

        List<Discrepancy> toDiscrepancies() {
            return discrepancies == null
                    ? List.of()
                    : discrepancies.stream()
                            .map(DiscrepancyRequest::toDiscrepancy)
                            .toList();
        }
    }

    /** Which lines are wrong, and what they would have said: the answers to compare a reconciliation with. */
    record PlantedResponse(
            Discrepancy.Reason reason, String pspRef, UUID paymentId, LineType type, long amount, String currency) {

        static PlantedResponse of(Settlements.Planted planted) {
            SettlementLine line = planted.line();
            return new PlantedResponse(
                    planted.reason(),
                    line.pspRef(),
                    line.paymentId(),
                    line.type(),
                    line.amount().amount(),
                    line.amount().currency().code());
        }
    }

    record SettlementResponse(UUID account, LocalDate date, int lines, List<PlantedResponse> planted) {

        static SettlementResponse of(Settlements.Closed closed) {
            return new SettlementResponse(
                    closed.file().account(),
                    closed.file().date(),
                    closed.file().lines().size(),
                    closed.planted().stream().map(PlantedResponse::of).toList());
        }
    }

    record ChargebackRequest(@NotNull UUID paymentId) {}

    record ChargebackResponse(UUID id, UUID paymentId, long amount, long fee, String currency) {

        static ChargebackResponse of(Chargeback chargeback) {
            return new ChargebackResponse(
                    chargeback.id(),
                    chargeback.paymentId(),
                    chargeback.amount().amount(),
                    chargeback.fee().amount(),
                    chargeback.amount().currency().code());
        }
    }
}
