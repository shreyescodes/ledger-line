package dev.ledgerline.psp.application;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.psp.domain.Chargeback;
import dev.ledgerline.psp.domain.Discrepancy;
import dev.ledgerline.psp.domain.LineType;
import dev.ledgerline.psp.domain.PaymentStatus;
import dev.ledgerline.psp.domain.PspPayment;
import dev.ledgerline.psp.domain.SettlementFile;
import dev.ledgerline.psp.domain.SettlementLine;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Settles each account once per UTC day. What was executed on a day, or before it and not settled
 * yet, goes into that day's file. A file never changes after it was made.
 */
public final class Settlements {

    private static final CurrencyCode INR = CurrencyCode.of("INR");
    private static final CurrencyCode USD = CurrencyCode.of("USD");
    private static final long UNANNOUNCED_AMOUNT = 30_000;

    private final PspSimulator psp;
    private final IdGenerator ids;
    private final Clock clock;
    private final Map<UUID, Books> books = new HashMap<>();

    public Settlements(PspSimulator psp, IdGenerator ids, Clock clock) {
        this.psp = psp;
        this.ids = ids;
        this.clock = clock;
    }

    /** Something to settle, and the day it happened. */
    private record Item(LocalDate day, SettlementLine line) {

        String id() {
            return line.type() + " " + line.pspRef();
        }
    }

    /** What was settled with one account so far. */
    private static final class Books {
        final Map<LocalDate, SettlementFile> files = new HashMap<>();
        final Set<String> settled = new HashSet<>();
        final Map<String, LocalDate> notBefore = new HashMap<>();
    }

    /**
     * A mistake that was planted.
     *
     * @param line the right line, or for an extra payment the line that shouldn't be there
     */
    public record Planted(Discrepancy.Reason reason, SettlementLine line) {}

    public record Closed(SettlementFile file, List<Planted> planted) {

        public Closed {
            planted = List.copyOf(planted);
        }
    }

    /** Accounts that have a file for this day. Everyone who ever paid gets one, even an empty one. */
    public synchronized List<UUID> accounts(LocalDate date) {
        if (!isOver(date)) {
            return books.entrySet().stream()
                    .filter(entry -> entry.getValue().files.containsKey(date))
                    .map(Map.Entry::getKey)
                    .sorted()
                    .toList();
        }
        return psp.payments().stream()
                .filter(payment -> !day(payment.createdAt()).isAfter(date))
                .map(payment -> payment.order().account())
                .distinct()
                .sorted()
                .toList();
    }

    /** The file for a day; empty if the day isn't over or the account has never paid by then. */
    public synchronized Optional<SettlementFile> file(UUID account, LocalDate date) {
        SettlementFile made = books(account).files.get(date);
        if (made != null) {
            return Optional.of(made);
        }
        if (!accounts(date).contains(account)) {
            return Optional.empty();
        }
        // Earlier days first, or their payments would end up in this file.
        unsettled(account).stream()
                .map(Item::day)
                .min(Comparator.naturalOrder())
                .filter(first -> first.isBefore(date))
                .ifPresent(first -> first.datesUntil(date)
                        .filter(day -> !books(account).files.containsKey(day))
                        .forEach(day -> close(account, day, List.of())));
        return Optional.of(close(account, date, List.of()).file());
    }

    /**
     * Makes the file for a day now, even if the day isn't over, and plants mistakes in it.
     *
     * @throws IllegalArgumentException if there already is a file, or no line that fits a mistake
     */
    public synchronized Closed close(UUID account, LocalDate date, List<Discrepancy> discrepancies) {
        Books own = books(account);
        if (own.files.containsKey(date)) {
            throw new IllegalArgumentException("there already is a file for " + date + ", and files don't change");
        }
        List<Item> items = new ArrayList<>(unsettled(account).stream()
                .filter(item -> !item.day().isAfter(date))
                .filter(item -> !own.notBefore.getOrDefault(item.id(), date).isAfter(date))
                .toList());
        Draft draft = new Draft(date, items);
        List<Planted> planted = discrepancies.stream().map(draft::plant).toList();
        SettlementFile file = new SettlementFile(account, date, draft.lines);
        own.files.put(date, file);
        items.stream().map(Item::id).filter(id -> !draft.late.contains(id)).forEach(own.settled::add);
        draft.late.forEach(id -> own.notBefore.put(id, date.plusDays(1)));
        return new Closed(file, planted);
    }

    private boolean isOver(LocalDate date) {
        return date.isBefore(day(clock.instant()));
    }

    private Books books(UUID account) {
        return books.computeIfAbsent(account, _ -> new Books());
    }

    /** What happened and isn't in any file yet, oldest first. */
    private List<Item> unsettled(UUID account) {
        record At(Instant time, Item item) {}
        List<At> all = new ArrayList<>();
        Map<UUID, PspPayment> payments = new HashMap<>();
        for (PspPayment payment : psp.payments()) {
            if (payment.order().account().equals(account) && payment.status() == PaymentStatus.SUCCEEDED) {
                payments.put(payment.order().paymentId(), payment);
                all.add(new At(payment.updatedAt(), item(payment)));
            }
        }
        for (Chargeback chargeback : psp.chargebacks()) {
            if (payments.containsKey(chargeback.paymentId())) {
                all.add(new At(chargeback.at(), item(chargeback, LineType.CHARGEBACK, chargeback.amount())));
                if (chargeback.fee().isPositive()) {
                    all.add(new At(chargeback.at(), item(chargeback, LineType.DISPUTE_FEE, chargeback.fee())));
                }
            }
        }
        Set<String> settled = books(account).settled;
        return all.stream()
                .sorted(Comparator.comparing(At::time))
                .map(At::item)
                .filter(item -> !settled.contains(item.id()))
                .toList();
    }

    private static Item item(PspPayment payment) {
        SettlementLine line = new SettlementLine(
                payment.pspRef(),
                payment.order().paymentId(),
                LineType.of(payment.order().kind()),
                payment.order().amount());
        return new Item(day(payment.updatedAt()), line);
    }

    private static Item item(Chargeback chargeback, LineType type, Money amount) {
        SettlementLine line = new SettlementLine(chargeback.id().toString(), chargeback.paymentId(), type, amount);
        return new Item(day(chargeback.at()), line);
    }

    private static LocalDate day(Instant instant) {
        return LocalDate.ofInstant(instant, ZoneOffset.UTC);
    }

    /** A file in the making. */
    private final class Draft {

        final LocalDate date;
        final List<SettlementLine> lines = new ArrayList<>();
        /** Lines nobody has tampered with, so that each mistake gets one of its own. */
        final List<SettlementLine> intact = new ArrayList<>();

        final Set<String> late = new HashSet<>();

        Draft(LocalDate date, List<Item> items) {
            this.date = date;
            items.forEach(item -> lines.add(item.line()));
            intact.addAll(lines);
        }

        Planted plant(Discrepancy wanted) {
            if (wanted.reason() == Discrepancy.Reason.MISSING_IN_LEDGER) {
                Money amount = Money.of(
                        wanted.amount() == null ? UNANNOUNCED_AMOUNT : wanted.amount(),
                        wanted.currency() == null ? INR : wanted.currency());
                SettlementLine extra =
                        new SettlementLine(PspSimulator.pspRef(ids.next()), null, LineType.PAY_IN, amount);
                lines.add(extra);
                return new Planted(wanted.reason(), extra);
            }
            SettlementLine line = intact.stream()
                    .filter(one ->
                            wanted.paymentId() == null || wanted.paymentId().equals(one.paymentId()))
                    .filter(one -> wanted.type() == null || wanted.type() == one.type())
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no line on " + date + " fits " + wanted));
            intact.remove(line);
            switch (wanted.reason()) {
                case AMOUNT_MISMATCH -> replace(line, line.withAmount(otherAmount(line, wanted)));
                case CURRENCY_MISMATCH -> replace(line, line.withAmount(otherCurrency(line, wanted)));
                case MISSING_IN_PSP -> lines.remove(line);
                case TIMING_DIFF -> {
                    lines.remove(line);
                    late.add(line.type() + " " + line.pspRef());
                }
                case DUPLICATE_IN_PSP -> lines.add(line);
                case MISSING_IN_LEDGER -> throw new IllegalStateException("handled above");
            }
            return new Planted(wanted.reason(), line);
        }

        private void replace(SettlementLine right, SettlementLine wrong) {
            if (wrong.equals(right)) {
                throw new IllegalArgumentException("that is what the line says anyway: " + right);
            }
            lines.set(lines.indexOf(right), wrong);
        }

        private Money otherAmount(SettlementLine line, Discrepancy wanted) {
            long amount = wanted.amount() == null ? line.amount().amount() + 100 : wanted.amount();
            return Money.of(amount, line.amount().currency());
        }

        private Money otherCurrency(SettlementLine line, Discrepancy wanted) {
            CurrencyCode other = line.amount().currency().equals(INR) ? USD : INR;
            return Money.of(line.amount().amount(), wanted.currency() == null ? other : wanted.currency());
        }
    }
}
