package dev.ledgerline.payment.adapter.in.scheduling;

import dev.ledgerline.payment.application.ChargebackProcessor;
import dev.ledgerline.payment.application.PaymentDispatcher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps payments moving when no request does: after a crash, while an outcome is unknown, and when
 * the PSP comes back. Every instance runs these; claims in the database keep them apart.
 */
@Component
class PaymentJobs {

    private final PaymentDispatcher dispatcher;
    private final ChargebackProcessor chargebacks;

    PaymentJobs(PaymentDispatcher dispatcher, ChargebackProcessor chargebacks) {
        this.dispatcher = dispatcher;
        this.chargebacks = chargebacks;
    }

    @Scheduled(fixedDelayString = "${payment.saga.poll-interval}")
    void continuePayments() {
        dispatcher.runDue();
    }

    @Scheduled(fixedDelayString = "${payment.saga.poll-interval}")
    void submitQueuedPayments() {
        dispatcher.runQueue();
    }

    @Scheduled(fixedDelayString = "${payment.saga.poll-interval}")
    void postChargebacks() {
        chargebacks.runDue();
    }
}
