package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Incident;
import java.time.Instant;

public interface Incidents {

    /** Opens an incident, unless the same one is open already. */
    void open(Incident incident, Instant now);
}
