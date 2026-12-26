package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.FakeLedger.Leg.credit;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.debit;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.FakeLedger.Leg;
import dev.ledgerline.reconciliation.FakePayments.Known;
import dev.ledgerline.reconciliation.application.Payments.Status;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** A tenant with customers and a merchant. Each payment is known to the ledger, payment-service and the PSP. */
final class Company {

    private static final AtomicInteger PSP_REFS = new AtomicInteger(1000);

    final TenantId tenant = new TenantId(UUID.randomUUID());
    final UUID alice;
    final UUID bob;
    final UUID chai;
    private final FakeLedger ledger;
    private final FakePayments payments;
    private final FakePsp psp;

    Company(FakeLedger ledger, FakePayments payments, FakePsp psp) {
        this.ledger = ledger;
        this.payments = payments;
        this.psp = psp;
        alice = ledger.open(tenant, "CUSTOMER_WALLET", "INR");
        bob = ledger.open(tenant, "CUSTOMER_WALLET", "INR");
        chai = ledger.open(tenant, "MERCHANT", "INR");
    }

    /** A line of a settlement file, before it is written. */
    record Line(String pspRef, UUID paymentId, String type, long amount, String currency) {

        Line withAmount(long other) {
            return new Line(pspRef, paymentId, type, other, currency);
        }

        Line withCurrency(String other) {
            return new Line(pspRef, paymentId, type, amount, other);
        }

        Line withoutPaymentId() {
            return new Line(pspRef, null, type, amount, currency);
        }

        private String csv(LocalDate day) {
            String payment = paymentId == null ? "" : paymentId.toString();
            return String.join(",", day.toString(), pspRef, payment, type, Long.toString(amount), currency);
        }
    }

    UUID own(String type) {
        return ledger.own(tenant, type, "INR");
    }

    UUID own(String type, String currency) {
        return ledger.own(tenant, type, currency);
    }

    /** The ledger balance as people read it: what a holder has, or what an own account holds. */
    long balance(UUID account) {
        boolean asset = account.equals(own("PSP_CLEARING"))
                || account.equals(own("SETTLEMENT_BANK"))
                || account.equals(own("WRITE_OFF"));
        return asset ? ledger.balance(account) : -ledger.balance(account);
    }

    Line topUp(LocalDate day, UUID wallet, long amount) {
        return pay(day, "TOP_UP", "PAY_IN", amount, debit(own("PSP_CLEARING"), amount), credit(wallet, amount));
    }

    Line transfer(LocalDate day, long amount) {
        return pay(day, "TRANSFER", "ON_US", amount, debit(alice, amount), credit(bob, amount));
    }

    Line payout(LocalDate day, long amount) {
        return pay(day, "PAYOUT", "PAY_OUT", amount, debit(chai, amount), credit(own("PSP_CLEARING"), amount));
    }

    Line pay(LocalDate day, String ledgerType, String lineType, long amount, Leg... legs) {
        UUID payment = UUID.randomUUID();
        UUID transaction = ledger.record(tenant, ledgerType, payment.toString(), noon(day), legs);
        Line line = new Line(pspRef(), payment, lineType, amount, "INR");
        payments.add(known(line, day, Status.COMPLETED, transaction, List.of(), ledgerType));
        return line;
    }

    /** A payment whose outcome payment-service never learned. The money is posted when it does. */
    Line unknown(LocalDate day, String ledgerType, String lineType, long amount, Leg... legs) {
        Line line = new Line(pspRef(), UUID.randomUUID(), lineType, amount, "INR");
        payments.add(known(line, day, Status.UNKNOWN, null, List.of(legs), ledgerType));
        return line;
    }

    Line inState(LocalDate day, Status status, long amount) {
        Line line = new Line(pspRef(), UUID.randomUUID(), "PAY_IN", amount, "INR");
        payments.add(known(line, day, status, null, List.of(), "TOP_UP"));
        return line;
    }

    private Known known(Line line, LocalDate day, Status status, UUID transaction, List<Leg> legs, String ledgerType) {
        Instant created = noon(day);
        return new Known(
                tenant,
                line.paymentId(),
                line.pspRef(),
                Money.of(line.amount(), line.currency()),
                status,
                transaction,
                created,
                created.plus(Duration.ofMinutes(5)),
                // Posted when the settlement file arrives, the morning after.
                () -> ledger.record(
                        tenant,
                        ledgerType,
                        line.paymentId().toString(),
                        noon(day.plusDays(1)),
                        legs.toArray(Leg[]::new)));
    }

    /** The payer's bank takes a payment back. The PSP's reference is the chargeback's id. */
    Line chargeback(LocalDate day, Line payment, String type, UUID chargeback) {
        long amount = type.equals("DISPUTE_FEE") ? 15_000 : payment.amount();
        var _ = ledger.record(
                tenant,
                type,
                chargeback.toString(),
                noon(day),
                debit(chai, amount),
                credit(own("PSP_CLEARING"), amount));
        return new Line(chargeback.toString(), payment.paymentId(), type, amount, "INR");
    }

    /** A pay-in that only the PSP knows. */
    static Line unannounced(long amount) {
        return new Line(pspRef(), null, "PAY_IN", amount, "INR");
    }

    private static String pspRef() {
        return "PSP-" + PSP_REFS.incrementAndGet();
    }

    void deliver(LocalDate day, Line... lines) {
        psp.deliver(tenant, day, csv(day, lines));
    }

    static String csv(LocalDate day, Line... lines) {
        StringBuilder csv = new StringBuilder("settlement_date,psp_ref,ledgerline_ref,type,amount,currency\n");
        for (Line line : lines) {
            csv.append(line.csv(day)).append('\n');
        }
        return csv.append("#END ").append(lines.length).append('\n').toString();
    }

    static Instant noon(LocalDate day) {
        return day.atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC);
    }
}
