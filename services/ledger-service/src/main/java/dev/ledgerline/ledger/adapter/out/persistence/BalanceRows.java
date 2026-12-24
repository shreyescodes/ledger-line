package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/** Reading {@code account_balance} rows, in one place. */
final class BalanceRows {

    /** Add conditions, an order, or {@code FOR UPDATE OF b}. */
    static final String SELECT = """
            SELECT b.account_id, b.tenant_id, a.type, b.currency, b.raw_balance, b.held, b.version
            FROM account_balance b
            JOIN account a ON a.id = b.account_id
            WHERE b.tenant_id = :tenant
            """;

    private BalanceRows() {}

    static AccountBalance map(ResultSet rs, int rowNum) throws SQLException {
        return new AccountBalance(
                new AccountId(rs.getObject("account_id", UUID.class)),
                new TenantId(rs.getObject("tenant_id", UUID.class)),
                AccountType.valueOf(rs.getString("type")),
                CurrencyCode.of(rs.getString("currency")),
                rs.getLong("raw_balance"),
                rs.getLong("held"),
                rs.getLong("version"));
    }
}
