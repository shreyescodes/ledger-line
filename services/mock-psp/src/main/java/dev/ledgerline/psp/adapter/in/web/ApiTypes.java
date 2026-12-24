package dev.ledgerline.psp.adapter.in.web;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.psp.domain.Behaviour;
import dev.ledgerline.psp.domain.Chargeback;
import dev.ledgerline.psp.domain.PaymentKind;
import dev.ledgerline.psp.domain.PaymentOrder;
import dev.ledgerline.psp.domain.PaymentStatus;
import dev.ledgerline.psp.domain.PspPayment;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

final class ApiTypes {

    private ApiTypes() {}

    record SubmitRequest(
            @NotNull UUID paymentId,
            @NotNull PaymentKind kind,
            @Positive long amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @NotNull Instant validUntil) {

        PaymentOrder toOrder() {
            return new PaymentOrder(paymentId, kind, Money.of(amount, currency), validUntil);
        }
    }

    record PaymentResponse(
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
