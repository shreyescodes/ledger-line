package dev.ledgerline.payment.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.PaymentService.NewPayment;
import dev.ledgerline.payment.application.PaymentService.View;
import dev.ledgerline.payment.application.PaymentStore.Transition;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PaymentType;
import dev.ledgerline.payment.domain.Vpa;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of the public API. Amounts are integers in minor units (ADR-0002). */
final class ApiTypes {

    private static final long MAX_AMOUNT = 1_000_000_000_000L;
    private static final String CURRENCY = "[A-Z]{3}";
    /** Opaque ids only, so names and phone numbers can't slip in (I11). */
    private static final String OPAQUE_REF = "[A-Za-z0-9_-]{1,64}";

    private ApiTypes() {}

    /**
     * A new payment.
     *
     * @param payerAccountId leave it out if the money comes from outside
     * @param payeeAccountId leave it out if it goes outside, or to an address
     * @param payeeAddress a payment address such as {@code alice@acme}, instead of {@code payeeAccountId}
     */
    record CreatePaymentRequest(
            @NotNull PaymentType type,
            UUID payerAccountId,
            UUID payeeAccountId,
            String payeeAddress,
            @Positive @Max(MAX_AMOUNT) long amount,
            @NotNull @Pattern(regexp = CURRENCY) String currency,
            @Pattern(regexp = OPAQUE_REF) String reference) {

        NewPayment toNewPayment() {
            return new NewPayment(
                    type,
                    payerAccountId,
                    payeeAccountId,
                    payeeAddress == null ? null : new Vpa(payeeAddress),
                    Money.of(amount, currency),
                    reference);
        }
    }

    record RefundRequest(
            @Positive @Max(MAX_AMOUNT) long amount,
            @NotNull @Pattern(regexp = CURRENCY) String currency,
            @Pattern(regexp = OPAQUE_REF) String reference) {}

    record PaymentResponse(
            UUID id,
            PaymentType type,
            PaymentState status,
            UUID payerAccountId,
            UUID payeeAccountId,
            long amount,
            long fee,
            String currency,
            UUID refundOf,
            String reference,
            String failureCode,
            UUID ledgerTransactionId,
            Instant createdAt,
            Instant updatedAt) {

        static PaymentResponse of(Payment payment) {
            PaymentTerms terms = payment.terms();
            return new PaymentResponse(
                    terms.id().value(),
                    terms.type(),
                    payment.state(),
                    terms.payer(),
                    terms.payee(),
                    terms.amount().amount(),
                    terms.fee().amount(),
                    terms.amount().currency().code(),
                    terms.refundOf() == null ? null : terms.refundOf().value(),
                    terms.reference(),
                    payment.failureCode(),
                    payment.transactionId(),
                    terms.createdAt(),
                    payment.stateSince());
        }
    }

    record TransitionResponse(PaymentState from, PaymentState to, String cause, Instant at) {

        static TransitionResponse of(Transition transition) {
            return new TransitionResponse(transition.from(), transition.to(), transition.cause(), transition.at());
        }
    }

    /** {@code escalated} means that the PSP never told us the outcome, and reconciliation has to find it. */
    record PaymentDetails(
            @JsonUnwrapped PaymentResponse payment,
            long refundedAmount,
            long chargedBackAmount,
            boolean escalated,
            List<TransitionResponse> history) {

        static PaymentDetails of(View view) {
            return new PaymentDetails(
                    PaymentResponse.of(view.payment()),
                    view.returned().refunds(),
                    view.returned().chargebacks(),
                    view.payment().escalatedAt() != null,
                    view.history().stream().map(TransitionResponse::of).toList());
        }
    }
}
