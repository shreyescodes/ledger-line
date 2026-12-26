package dev.ledgerline.psp.domain;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * A payer's bank took a payment back.
 *
 * @param fee what the PSP charges the tenant for the dispute, on top
 */
public record Chargeback(UUID id, UUID paymentId, String pspRef, Money amount, Money fee, Instant at) {}
