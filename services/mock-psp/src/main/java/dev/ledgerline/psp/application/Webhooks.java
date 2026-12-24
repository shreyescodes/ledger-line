package dev.ledgerline.psp.application;

import dev.ledgerline.psp.domain.PspEvent;
import java.time.Duration;

/** Tells the client what happened, without making anybody wait for it. */
public interface Webhooks {

    void send(PspEvent event, Duration delay);
}
