package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.CreatePaymentRequest;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.PaymentDetails;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.RefundRequest;
import dev.ledgerline.payment.application.PaymentService;
import dev.ledgerline.payment.application.PaymentService.NewPayment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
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

/**
 * The public payment API. A write answers 201 when the payment is finished, successfully or not,
 * and 202 while it isn't: see {@code status}, and follow {@code Location} for news.
 */
@RestController
@RequestMapping("/v1/payments")
class PaymentController {

    private final PaymentService payments;
    private final WriteRequests writes;

    PaymentController(PaymentService payments, WriteRequests writes) {
        this.payments = payments;
        this.writes = writes;
    }

    @PostMapping
    ResponseEntity<byte[]> create(
            @CurrentTenant UUID tenant, @Valid @RequestBody CreatePaymentRequest request, HttpServletRequest http) {
        IdempotencyKey key = WriteRequests.key(http);
        NewPayment payment = request.toNewPayment();
        return WriteRequests.respond(payments.create(
                new TenantId(tenant), key, writes.fingerprint(http, request), payment, writes.payment(http)));
    }

    @GetMapping("/{paymentId}")
    PaymentDetails payment(@CurrentTenant UUID tenant, @PathVariable UUID paymentId) {
        return PaymentDetails.of(payments.view(new TenantId(tenant), new PaymentId(paymentId)));
    }

    /** Gives back all or part of a merchant payment. The refund is a payment of its own. */
    @PostMapping("/{paymentId}/refunds")
    ResponseEntity<byte[]> refund(
            @CurrentTenant UUID tenant,
            @PathVariable UUID paymentId,
            @Valid @RequestBody RefundRequest request,
            HttpServletRequest http) {
        IdempotencyKey key = WriteRequests.key(http);
        return WriteRequests.respond(payments.refund(
                new TenantId(tenant),
                key,
                writes.fingerprint(http, request),
                new PaymentId(paymentId),
                Money.of(request.amount(), request.currency()),
                request.reference(),
                writes.payment(http)));
    }
}
