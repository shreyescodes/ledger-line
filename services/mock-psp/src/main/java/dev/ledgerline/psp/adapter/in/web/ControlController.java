package dev.ledgerline.psp.adapter.in.web;

import dev.ledgerline.psp.adapter.in.web.ApiTypes.BehaviourRequest;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.ChargebackRequest;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.ChargebackResponse;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.PaymentResponse;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.SettlementRequest;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.SettlementResponse;
import dev.ledgerline.psp.application.PspSimulator;
import dev.ledgerline.psp.application.Settlements;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** For tests and demos: makes the PSP misbehave, and shows what it really did. */
@RestController
@RequestMapping("/control")
@ConditionalOnBooleanProperty("psp.control-enabled")
class ControlController {

    private final PspSimulator psp;
    private final Settlements settlements;

    ControlController(PspSimulator psp, Settlements settlements) {
        this.psp = psp;
        this.settlements = settlements;
    }

    @GetMapping("/behaviour")
    BehaviourRequest behaviour() {
        return BehaviourRequest.of(psp.behaviour());
    }

    /** Replaces the whole behaviour: whatever is left out goes back to normal. */
    @PutMapping("/behaviour")
    BehaviourRequest behave(@Valid @RequestBody BehaviourRequest request) {
        psp.behave(request.toBehaviour());
        return behaviour();
    }

    @GetMapping("/payments")
    List<PaymentResponse> payments() {
        return psp.payments().stream().map(PaymentResponse::of).toList();
    }

    @PostMapping("/chargebacks")
    @ResponseStatus(HttpStatus.CREATED)
    ChargebackResponse chargeBack(@Valid @RequestBody ChargebackRequest request) {
        return ChargebackResponse.of(psp.chargeBack(request.paymentId()));
    }

    /** Makes a settlement file right now instead of after midnight, with mistakes in it if you like. */
    @PostMapping("/settlements")
    @ResponseStatus(HttpStatus.CREATED)
    SettlementResponse settle(@Valid @RequestBody SettlementRequest request) {
        return SettlementResponse.of(settlements.close(request.account(), request.date(), request.toDiscrepancies()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail impossible(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }
}
