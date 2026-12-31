package dev.ledgerline.ledger.application;

/**
 * Tuning shared by the posting strategies.
 *
 * @param feeParts among how many parts a tenant's account for fees shares its postings (ADR-0047). It
 *     can go up and down at any time: the parts stay, and only new postings go elsewhere
 */
public record PostingOptions(int maxAttempts, int feeParts) {

    /** Also the limit in the database. */
    public static final int MAX_PARTS = 16;

    public PostingOptions {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        if (feeParts < 1 || feeParts > MAX_PARTS) {
            throw new IllegalArgumentException("feeParts must be between 1 and " + MAX_PARTS);
        }
    }
}
