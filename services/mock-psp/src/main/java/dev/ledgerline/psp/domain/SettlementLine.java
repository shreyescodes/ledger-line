package dev.ledgerline.psp.domain;

import dev.ledgerline.common.money.Money;
import java.util.UUID;

/**
 * One line of a settlement file.
 *
 * @param pspRef the PSP's own reference: of the payment, or for a chargeback and its fee the
 *     chargeback's id, as in the webhook
 * @param paymentId the client's payment id; null if the client never sent us one
 */
public record SettlementLine(String pspRef, UUID paymentId, LineType type, Money amount) {

    public SettlementLine withAmount(Money other) {
        return new SettlementLine(pspRef, paymentId, type, other);
    }
}
