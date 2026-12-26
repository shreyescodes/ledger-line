package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The PSP's file format: a header, one line per item, and a last line that says how many there are.
 * It is read strictly, because a guess about somebody's money is worse than no file.
 */
public final class SettlementFormat {

    private static final String HEADER = "settlement_date,psp_ref,ledgerline_ref,type,amount,currency";
    private static final int COLUMNS = 6;
    private static final Pattern PSP_REF = Pattern.compile("[A-Za-z0-9_.:-]{1,100}");
    /** At most 13 digits: more than the ledger takes at once, and a day's sum still fits in a long. */
    private static final Pattern AMOUNT = Pattern.compile("[1-9][0-9]{0,12}");

    private static final Pattern END = Pattern.compile("#END (0|[1-9][0-9]{0,8})");

    private SettlementFormat() {}

    /**
     * Reads one item.
     *
     * @param number its position among the items, from 1
     */
    public static SettlementLine line(LocalDate day, int number, String text) {
        String[] columns = text.split(",", -1);
        if (columns.length != COLUMNS) {
            throw BadSettlementFileException.at(number, "it has " + columns.length + " columns instead of " + COLUMNS);
        }
        if (!columns[0].equals(day.toString())) {
            throw BadSettlementFileException.at(number, "it is for " + columns[0] + " and not for " + day);
        }
        if (!PSP_REF.matcher(columns[1]).matches()) {
            throw BadSettlementFileException.at(number, "psp_ref '" + columns[1] + "'");
        }
        return new SettlementLine(
                day,
                number,
                columns[1],
                columns[2].isEmpty() ? null : paymentId(number, columns[2]),
                type(number, columns[3]),
                amount(number, columns[4], columns[5]));
    }

    private static UUID paymentId(int number, String text) {
        try {
            UUID id = UUID.fromString(text);
            // fromString also takes "1-1-1-1-1".
            if (id.toString().equals(text.toLowerCase(Locale.ROOT))) {
                return id;
            }
        } catch (IllegalArgumentException e) {
            // Refused below.
        }
        throw BadSettlementFileException.at(number, "ledgerline_ref '" + text + "'");
    }

    private static ItemType type(int number, String text) {
        for (ItemType type : ItemType.values()) {
            if (type != ItemType.OTHER && type.name().equals(text)) {
                return type;
            }
        }
        throw BadSettlementFileException.at(number, "type '" + text + "'");
    }

    private static Money amount(int number, String amount, String currency) {
        if (!AMOUNT.matcher(amount).matches()) {
            throw BadSettlementFileException.at(number, "amount '" + amount + "'");
        }
        try {
            return Money.of(Long.parseLong(amount), CurrencyCode.of(currency));
        } catch (IllegalArgumentException e) {
            throw BadSettlementFileException.at(number, "currency '" + currency + "'");
        }
    }

    /** Checks a whole file, one line of text at a time, before any of it is used. */
    public static final class Checker {

        private final LocalDate day;
        private boolean header;
        private int items;
        private boolean ended;

        public Checker(LocalDate day) {
            this.day = day;
        }

        public void accept(String text) {
            if (ended) {
                throw new BadSettlementFileException("the settlement file goes on after its end");
            }
            if (!header) {
                if (!text.equals(HEADER)) {
                    throw new BadSettlementFileException("the settlement file starts with '" + text + "'");
                }
                header = true;
                return;
            }
            Matcher end = END.matcher(text);
            if (end.matches()) {
                int promised = Integer.parseInt(end.group(1));
                if (promised != items) {
                    throw new BadSettlementFileException(
                            "the settlement file has " + items + " lines and says it has " + promised);
                }
                ended = true;
                return;
            }
            line(day, items + 1, text);
            items++;
        }

        /** Call it after the last line. Returns how many items the file has. */
        public int finish() {
            if (!ended) {
                throw new BadSettlementFileException("the settlement file was cut off after " + items + " lines");
            }
            return items;
        }
    }
}
