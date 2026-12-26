package dev.ledgerline.reconciliation.adapter.out.persistence;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.ItemType;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Conversions between Java and Postgres types. */
final class Columns {

    private Columns() {}

    static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    static LocalDate date(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDate.class);
    }

    static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    static Integer integer(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, Integer.class);
    }

    /** From the columns of settlement_line. */
    static SettlementLine line(ResultSet rs) throws SQLException {
        return new SettlementLine(
                date(rs, "day"),
                rs.getInt("number"),
                rs.getString("psp_ref"),
                uuid(rs, "payment_id"),
                ItemType.valueOf(rs.getString("type")),
                Money.of(rs.getLong("amount"), rs.getString("currency")));
    }

    /** From the columns of book_item. */
    static BookItem book(ResultSet rs) throws SQLException {
        return new BookItem(
                uuid(rs, "transaction_id"),
                ItemType.valueOf(rs.getString("type")),
                rs.getString("reference"),
                Money.of(rs.getLong("amount"), rs.getString("currency")),
                Money.of(rs.getLong("effect"), rs.getString("currency")),
                new MatchKey(rs.getString("match_key")),
                instant(rs, "recorded_at"));
    }
}
