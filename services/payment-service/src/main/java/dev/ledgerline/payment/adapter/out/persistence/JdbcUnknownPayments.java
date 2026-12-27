package dev.ledgerline.payment.adapter.out.persistence;

import dev.ledgerline.payment.application.UnknownPayments;
import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.tenancy.EveryTenant;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** Uses the jobs role, because the service's own can only write rows of the tenant it works for. */
@Repository
class JdbcUnknownPayments implements UnknownPayments {

    private final EveryTenant everyTenant;
    private final TransactionTemplate transactions;

    JdbcUnknownPayments(EveryTenant everyTenant) {
        this.everyTenant = everyTenant;
        this.transactions = new TransactionTemplate(everyTenant.transactionManager());
    }

    @Override
    public void report(UUID event, String type, PaymentId payment, String detail, Instant now) {
        transactions.executeWithoutResult(_ -> {
            if (JdbcWebhookEvents.record(everyTenant.jdbc(), event, type, null, payment, now)) {
                Incident incident = new Incident(null, payment.value(), Incident.Kind.UNKNOWN_PAYMENT, detail);
                JdbcIncidents.open(everyTenant.jdbc(), incident, now);
            }
        });
    }
}
