package dev.ledgerline.reconciliation.domain;

import java.time.LocalDate;

/**
 * Where a settlement line is: in which day's file, and where in it.
 *
 * @param number from 1
 */
public record LinePosition(LocalDate day, int number) {

    /** Reads what {@link #toString} wrote. */
    public static LinePosition parse(String text) {
        int slash = text.indexOf('/');
        return new LinePosition(LocalDate.parse(text.substring(0, slash)), Integer.parseInt(text.substring(slash + 1)));
    }

    @Override
    public String toString() {
        return day + "/" + number;
    }
}
