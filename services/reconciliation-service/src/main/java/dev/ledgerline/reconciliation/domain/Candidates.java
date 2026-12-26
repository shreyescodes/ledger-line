package dev.ledgerline.reconciliation.domain;

import java.util.List;
import java.util.UUID;

/**
 * Everything that is still open for one key.
 *
 * @param lines oldest first
 * @param books oldest first
 * @param paired whether another line was already matched with this key's transaction
 * @param givenUpInPsp the break of a transaction with this key that was MISSING_IN_PSP; or null
 * @param givenUpInLedger the break of a line with this key that was MISSING_IN_LEDGER; or null
 */
public record Candidates(
        MatchKey key,
        List<OpenLine> lines,
        List<BookItem> books,
        boolean paired,
        UUID givenUpInPsp,
        UUID givenUpInLedger) {

    /**
     * A line that has no transaction yet.
     *
     * @param outlook what payment-service said; null if it wasn't asked, because the books have it
     * @param note why
     */
    public record OpenLine(SettlementLine line, Outlook outlook, String note) {}

    public Candidates {
        lines = List.copyOf(lines);
        books = List.copyOf(books);
    }
}
