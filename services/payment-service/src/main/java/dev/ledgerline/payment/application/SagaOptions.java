package dev.ledgerline.payment.application;

import java.time.Duration;

/**
 * Time limits of the saga (DOMAIN.md §10).
 *
 * @param lease how long a payment belongs to whoever is working on it. Must be longer than the
 *     slowest step, which is a submission with all its retries.
 * @param pspValidity how long after submission the PSP may still execute a payment
 * @param pspClockMargin how far the PSP's clock may be off
 * @param queueLimit how long a payment waits for the PSP to come back before it is given up
 * @param pollingBudget how long an unknown outcome is polled before it is escalated
 * @param polling pauses between status checks
 * @param retry pauses between attempts when the ledger doesn't answer
 */
public record SagaOptions(
        Duration lease,
        Duration pspValidity,
        Duration pspClockMargin,
        Duration queueLimit,
        Duration pollingBudget,
        Backoff polling,
        Backoff retry) {}
