package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Lines and ledger transactions for tests. */
final class Samples {

    static final LocalDate DAY = LocalDate.parse("2026-11-02");

    private Samples() {}

    static Instant noon(LocalDate day) {
        return day.atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC);
    }

    static SettlementLine line(LocalDate day, int number, ItemType type, UUID payment, Money amount) {
        return new SettlementLine(day, number, "psp-" + payment, payment, type, amount);
    }

    static BookItem book(LocalDate day, ItemType type, UUID payment, Money amount) {
        return new BookItem(
                UUID.randomUUID(),
                type,
                payment.toString(),
                amount,
                type.effect(amount),
                MatchKey.of(type, payment.toString()),
                noon(day));
    }
}
