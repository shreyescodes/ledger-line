package dev.ledgerline.psp.application;

import dev.ledgerline.psp.domain.PspPayment;

/** What the client gets back, faults included. The web layer acts it out. */
public sealed interface Reply {

    record Answer(PspPayment payment) implements Reply {}

    record NotFound() implements Reply {}

    /** The id was used before for a different payment. */
    record Conflict() implements Reply {}

    record ServerError(int status) implements Reply {}

    record Silence() implements Reply {}

    record BrokenConnection() implements Reply {}
}
