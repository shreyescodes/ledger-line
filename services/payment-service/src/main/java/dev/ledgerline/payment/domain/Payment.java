package dev.ledgerline.payment.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A payment and how far it has got. Immutable: each step returns a new one, and a step that the
 * state machine doesn't allow throws.
 *
 * @param cause why the payment is in this state, for its history
 * @param cleared the checks passed. From then on the ledger may hold funds for this payment, even
 *     if we don't know the hold's id yet.
 * @param holdId the ledger hold; null if there is none
 * @param pspRef the PSP's name for the payment, once it confirmed it
 * @param transactionId the ledger transaction, once posted
 * @param failureCode why the payment didn't happen; null unless it failed
 * @param validUntil the PSP doesn't execute the payment after this
 * @param stateSince when it got into this state
 * @param attempts failed attempts at the next step
 * @param nextAttemptAt when somebody should look at it again; null if nobody needs to
 * @param escalatedAt when we stopped asking the PSP and left it to reconciliation
 */
public record Payment(
        PaymentTerms terms,
        PaymentState state,
        String cause,
        boolean cleared,
        UUID holdId,
        String pspRef,
        UUID transactionId,
        String failureCode,
        Instant validUntil,
        Instant stateSince,
        int attempts,
        Instant nextAttemptAt,
        Instant escalatedAt) {

    public Payment {
        Objects.requireNonNull(terms, "terms");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(cause, "cause");
        Objects.requireNonNull(stateSince, "stateSince");
    }

    /** What an answer from the PSP means for this payment. */
    public enum Effect {
        /** It is news. */
        APPLIES,
        /** We knew that already: a repeated or late message. */
        KNOWN,
        /** It doesn't fit what we know. A person has to look at it (invariant I14). */
        CONTRADICTS
    }

    public static Payment initiated(PaymentTerms terms) {
        return new Payment(
                terms,
                PaymentState.INITIATED,
                "requested",
                false,
                null,
                null,
                null,
                null,
                null,
                terms.createdAt(),
                0,
                terms.createdAt(),
                null);
    }

    public PaymentId id() {
        return terms.id();
    }

    public TenantId tenant() {
        return terms.tenant();
    }

    /** How long the payment took, or has taken up to its latest step. */
    public Duration age() {
        return Duration.between(terms.createdAt(), stateSince);
    }

    /**
     * How the payment ended.
     *
     * @throws IllegalStateException if it hasn't
     */
    public PaymentOutcome outcome() {
        return PaymentOutcome.of(this);
    }

    public Payment checksPassed() {
        return with(true, validUntil, attempts, nextAttemptAt, escalatedAt);
    }

    public Payment fundsHeld(UUID hold, Instant now) {
        return move(PaymentState.FUNDS_HELD, "funds held", hold, null, null, null, now);
    }

    /** Saved before the request is sent, so a crash can't make us forget that we asked. */
    public Payment submitted(Instant deadline, Instant now) {
        return with(cleared, deadline, attempts, nextAttemptAt, escalatedAt)
                .move(PaymentState.PSP_SUBMITTED, "sent to the PSP", holdId, null, null, null, now);
    }

    public Payment queued(String why, Instant now) {
        return move(PaymentState.PENDING_PSP, why, holdId, null, null, null, now);
    }

    public Payment unknown(String why, Instant now) {
        return move(PaymentState.PSP_UNKNOWN, why, holdId, null, null, null, now);
    }

    public Payment posted(UUID transaction, Instant now) {
        return move(PaymentState.POSTED, "posted to the ledger", holdId, pspRef, transaction, null, now);
    }

    public Payment completed(Instant now) {
        return move(PaymentState.COMPLETED, "done", holdId, pspRef, transactionId, null, now);
    }

    public Payment compensated(Instant now) {
        return move(PaymentState.COMPENSATED, "hold released", holdId, null, null, failureCode, now);
    }

    /**
     * The payment won't happen. If funds are held they have to be released first.
     *
     * <p>Never call this for a payment that the PSP may have executed (invariant I15).
     */
    public Payment failed(String code, String why, Instant now) {
        PaymentState next = holdId == null ? PaymentState.FAILED : PaymentState.COMPENSATING;
        return move(next, why, holdId, null, null, code, now);
    }

    public Effect effectOf(PspAnswer.Definite answer) {
        return switch (answer) {
            case PspAnswer.Succeeded(var _, var moved) -> {
                if (!moved.equals(terms.amount())) {
                    yield Effect.CONTRADICTS;
                }
                if (state.awaitsPsp()) {
                    yield Effect.APPLIES;
                }
                yield state.succeededAtPsp() ? Effect.KNOWN : Effect.CONTRADICTS;
            }
            case PspAnswer.Declined _ -> {
                if (state.awaitsPsp()) {
                    yield Effect.APPLIES;
                }
                boolean gaveUp = state == PaymentState.COMPENSATING || (state.isFinal() && !state.succeededAtPsp());
                yield gaveUp ? Effect.KNOWN : Effect.CONTRADICTS;
            }
        };
    }

    /**
     * Applies an answer that {@linkplain #effectOf applies}.
     *
     * @param source who told us
     */
    public Payment answered(PspAnswer.Definite answer, String source, Instant now) {
        if (effectOf(answer) != Effect.APPLIES) {
            throw new IllegalStateException(answer + " doesn't apply to payment " + id() + " in " + state);
        }
        return switch (answer) {
            case PspAnswer.Succeeded(var ref, var _) ->
                move(PaymentState.PSP_CONFIRMED, "confirmed by " + source, holdId, ref, null, null, now);
            case PspAnswer.Declined(var reason) -> failed(reason, "declined by " + source, now);
        };
    }

    /** Whether "never heard of it" is the PSP's last word, given when it was asked. */
    public boolean pspCanNoLongerExecute(Instant asked, Duration margin) {
        return validUntil != null && asked.isAfter(validUntil.plus(margin));
    }

    /** The next step didn't work out this time. */
    public Payment retryAt(Instant next) {
        return schedule(attempts + 1, next, escalatedAt);
    }

    /** Nobody else touches the payment before then, unless it changes. */
    public Payment leasedUntil(Instant until) {
        return schedule(attempts, until, escalatedAt);
    }

    /** Stops asking the PSP. The hold stays, and a webhook or reconciliation can still settle it. */
    public Payment escalated(Instant now) {
        if (state != PaymentState.PSP_UNKNOWN) {
            throw new IllegalStateException("only an unknown outcome is escalated, not " + state);
        }
        return schedule(attempts, null, now);
    }

    /** Takes it out of automatic processing until a person has looked at it. */
    public Payment parked() {
        return schedule(attempts, null, escalatedAt);
    }

    private Payment schedule(int newAttempts, Instant next, Instant escalated) {
        return with(cleared, validUntil, newAttempts, next, escalated);
    }

    private Payment with(boolean newCleared, Instant deadline, int newAttempts, Instant next, Instant newEscalatedAt) {
        return new Payment(
                terms,
                state,
                cause,
                newCleared,
                holdId,
                pspRef,
                transactionId,
                failureCode,
                deadline,
                stateSince,
                newAttempts,
                next,
                newEscalatedAt);
    }

    private Payment move(
            PaymentState next, String why, UUID hold, String ref, UUID transaction, String code, Instant now) {
        if (!state.next().contains(next)) {
            throw new IllegalStateException("payment " + id() + " can't go from " + state + " to " + next);
        }
        return new Payment(
                terms,
                next,
                why,
                cleared,
                hold,
                ref,
                transaction,
                code,
                validUntil,
                now,
                0,
                next.isFinal() ? null : now,
                escalatedAt);
    }
}
