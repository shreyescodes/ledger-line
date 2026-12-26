package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.Candidates.OpenLine;
import dev.ledgerline.reconciliation.domain.Finding.Broken;
import dev.ledgerline.reconciliation.domain.Finding.Matched;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Compares the two sides (DOMAIN.md §8.2, ADR-0026). Every open line and transaction ends up in
 * exactly one finding.
 *
 * @param timingWindowDays how many days one side may be behind the other
 */
public record Matching(int timingWindowDays) {

    public Matching {
        if (timingWindowDays < 0) {
            throw new IllegalArgumentException("the timing window can't be negative: " + timingWindowDays);
        }
    }

    /**
     * Decides about everything with one key.
     *
     * @param day the settlement day that is being reconciled
     */
    public List<Finding> decide(Candidates candidates, LocalDate day) {
        List<Finding> findings = new ArrayList<>();
        List<OpenLine> lines = new ArrayList<>(candidates.lines());
        List<BookItem> books = new ArrayList<>(candidates.books());

        if (candidates.paired()) {
            lines.forEach(extra -> findings.add(duplicate(extra.line(), "an earlier line")));
            lines.clear();
        } else if (!lines.isEmpty()) {
            BookItem book = books.isEmpty() ? null : books.removeFirst();
            OpenLine first = takeBest(lines, book);
            findings.add(
                    book == null ? withoutBook(first, candidates.givenUpInPsp(), day) : compare(first.line(), book));
            lines.forEach(
                    extra -> findings.add(duplicate(extra.line(), first.line().where())));
        }
        books.forEach(book -> findings.add(withoutLine(book, candidates.givenUpInLedger(), day)));
        return findings;
    }

    /** If the PSP lists something twice, the line that agrees with the books is the real one. */
    private static OpenLine takeBest(List<OpenLine> lines, BookItem book) {
        for (OpenLine line : lines) {
            if (book != null && line.line().amount().equals(book.amount())) {
                lines.remove(line);
                return line;
            }
        }
        return lines.removeFirst();
    }

    private static Finding compare(SettlementLine line, BookItem book) {
        Money settled = line.amount();
        if (settled.equals(book.amount())) {
            return new Matched(line, book);
        }
        Reason reason =
                settled.currency().equals(book.amount().currency()) ? Reason.AMOUNT_MISMATCH : Reason.CURRENCY_MISMATCH;
        return new Broken(reason, line, book, "the PSP settled " + settled + ", the books have " + book.amount(), null);
    }

    private static Finding duplicate(SettlementLine line, String original) {
        return new Broken(Reason.DUPLICATE_IN_PSP, line, null, "the PSP listed this already, in " + original, null);
    }

    private Finding withoutBook(OpenLine open, UUID givenUp, LocalDate day) {
        SettlementLine line = open.line();
        if (givenUp != null) {
            return new Broken(
                    Reason.MISSING_IN_LEDGER,
                    line,
                    null,
                    "the PSP settled this so late that its transaction was given up as MISSING_IN_PSP before",
                    givenUp);
        }
        String note = open.note() == null ? "the books don't have it" : open.note();
        if (open.outlook() == Outlook.NOT_COMING) {
            return new Broken(Reason.MISSING_IN_LEDGER, line, null, note, null);
        }
        return isWithinWindow(line.day(), day)
                ? new Broken(Reason.TIMING_DIFF, line, null, "not in the books yet: " + note, null)
                : new Broken(Reason.MISSING_IN_LEDGER, line, null, "still not in the books: " + note, null);
    }

    private Finding withoutLine(BookItem book, UUID givenUp, LocalDate day) {
        if (book.type() == ItemType.OTHER) {
            return new Broken(
                    Reason.MISSING_IN_PSP,
                    null,
                    book,
                    "a ledger transaction moved PSP_CLEARING without a payment behind it",
                    null);
        }
        if (givenUp != null) {
            return new Broken(
                    Reason.MISSING_IN_PSP,
                    null,
                    book,
                    "this was booked so late that its line was given up as MISSING_IN_LEDGER before",
                    givenUp);
        }
        return isWithinWindow(book.day(), day)
                ? new Broken(Reason.TIMING_DIFF, null, book, "the PSP hasn't settled this yet", null)
                : new Broken(
                        Reason.MISSING_IN_PSP,
                        null,
                        book,
                        "the PSP didn't settle this within " + timingWindowDays + " days",
                        null);
    }

    private boolean isWithinWindow(LocalDate itemDay, LocalDate today) {
        return today.isBefore(itemDay.plusDays(timingWindowDays));
    }
}
