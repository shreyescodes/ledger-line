package dev.ledgerline.payment.domain;

import dev.ledgerline.common.money.Money;

/**
 * What we know after asking the PSP. Only a {@link Definite} answer may move money or give it back;
 * everything else means "ask again" (ADR-0006).
 */
public sealed interface PspAnswer {

    /** The PSP decided, and its decision is final. */
    sealed interface Definite extends PspAnswer {}

    /**
     * It moved the money.
     *
     * @param amount how much, in the PSP's own words
     */
    record Succeeded(String pspRef, Money amount) implements Definite {}

    record Declined(String reason) implements Definite {}

    /** It has the payment and hasn't decided yet. */
    record Processing() implements PspAnswer {}

    /** It never got the payment, or not yet. Final only after the payment's deadline. */
    record NotFound() implements PspAnswer {}

    /** It may or may not have executed the payment: a timeout, a broken connection, a server error. */
    record NoAnswer(String why) implements PspAnswer {}

    /** Certain not to have reached the PSP. */
    record NeverSent(String why) implements PspAnswer {}
}
