package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Something in the books that the PSP should have settled too: a ledger transaction, in one currency.
 *
 * @param amount without a sign
 * @param effect what it adds to PSP_CLEARING, i.e. to what the PSP owes the tenant
 */
public record BookItem(
        UUID transactionId,
        ItemType type,
        String reference,
        Money amount,
        Money effect,
        MatchKey key,
        Instant recordedAt) {

    private static final String CLEARING = "PSP_CLEARING";

    /** The UTC day it was recorded on. The PSP may have executed it the day before. */
    public LocalDate day() {
        return LocalDate.ofInstant(recordedAt, ZoneOffset.UTC);
    }

    /**
     * What a ledger transaction means for the settlement. Usually one item; none if the PSP has
     * nothing to do with it. Whatever else moved PSP_CLEARING becomes an {@link ItemType#OTHER} per
     * currency, because it has to be explained.
     */
    public static List<BookItem> of(LedgerTransaction transaction) {
        Map<CurrencyCode, List<LedgerTransaction.Entry>> byCurrency = transaction.entries().stream()
                .collect(Collectors.groupingBy(entry -> entry.amount().currency()));
        return byCurrency.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().code()))
                .flatMap(entry -> of(transaction, entry.getKey(), entry.getValue(), byCurrency.size() == 1).stream())
                .toList();
    }

    private static List<BookItem> of(
            LedgerTransaction transaction,
            CurrencyCode currency,
            List<LedgerTransaction.Entry> entries,
            boolean onlyCurrency) {
        long moved = 0;
        long debits = 0;
        for (LedgerTransaction.Entry entry : entries) {
            if (entry.accountType().equals(CLEARING)) {
                moved = Math.addExact(moved, entry.signed());
            }
            if (entry.side() == Side.DEBIT) {
                debits = Math.addExact(debits, entry.amount().amount());
            }
        }
        ItemType type =
                onlyCurrency && transaction.reference() != null ? type(transaction.type(), moved) : ItemType.OTHER;
        if (type == ItemType.OTHER && moved == 0) {
            return List.of();
        }
        MatchKey key = type == ItemType.OTHER
                ? MatchKey.unmatchable(transaction.id())
                : MatchKey.of(type, transaction.reference());
        return List.of(new BookItem(
                transaction.id(),
                type,
                transaction.reference(),
                // Nothing moves through the PSP on us, so there it is what the payer paid.
                Money.of(moved == 0 ? debits : Math.absExact(moved), currency),
                Money.of(moved, currency),
                key,
                transaction.recordedAt()));
    }

    /** The direction decides, not the name: a payment from a wallet is on us, one from outside a pay-in. */
    private static ItemType type(String ledgerType, long moved) {
        return switch (ledgerType) {
            case "TOP_UP", "TRANSFER", "PAYMENT", "REFUND", "PAYOUT" -> {
                if (moved == 0) {
                    yield ItemType.ON_US;
                }
                yield moved > 0 ? ItemType.PAY_IN : ItemType.PAY_OUT;
            }
            case "CHARGEBACK" -> moved < 0 ? ItemType.CHARGEBACK : ItemType.OTHER;
            case "DISPUTE_FEE" -> moved < 0 ? ItemType.DISPUTE_FEE : ItemType.OTHER;
            default -> ItemType.OTHER;
        };
    }
}
