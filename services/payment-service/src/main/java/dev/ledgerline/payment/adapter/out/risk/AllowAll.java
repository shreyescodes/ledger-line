package dev.ledgerline.payment.adapter.out.risk;

import dev.ledgerline.payment.application.RiskCheck;
import dev.ledgerline.payment.domain.PaymentTerms;
import org.springframework.stereotype.Component;

/** Stands in until there is a real risk check. */
@Component
class AllowAll implements RiskCheck {

    @Override
    public boolean allows(PaymentTerms payment) {
        return true;
    }
}
