package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.ledger.application.AccountStore;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.SystemAccountExistsException;
import dev.ledgerline.ledger.domain.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcAccountStore implements AccountStore {

    private static final String SELECT_ACCOUNT =
            "SELECT id, tenant_id, type, currency, holder_ref, created_at FROM account WHERE tenant_id = :tenant ";

    private final JdbcClient jdbc;

    JdbcAccountStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void create(Account account) {
        Timestamp createdAt = Timestamp.from(account.createdAt());
        int created = jdbc.sql("""
                        INSERT INTO account (id, tenant_id, type, currency, holder_ref, created_at)
                        VALUES (:id, :tenant, :type, :currency, :holderRef, :createdAt)
                        ON CONFLICT (tenant_id, type, currency)
                            WHERE type NOT IN ('CUSTOMER_WALLET', 'MERCHANT') DO NOTHING
                        """)
                .param("id", account.id().value())
                .param("tenant", account.tenantId().value())
                .param("type", account.type().name())
                .param("currency", account.currency().code())
                .param("holderRef", account.holderRef())
                .param("createdAt", createdAt)
                .update();
        if (created == 0) {
            throw new SystemAccountExistsException(account.type(), account.currency());
        }
        jdbc.sql("""
                        INSERT INTO account_balance
                            (account_id, tenant_id, currency, normal_sign, non_negative, raw_balance, version, updated_at)
                        VALUES (:id, :tenant, :currency, :normalSign, :nonNegative, 0, 0, :updatedAt)
                        """)
                .param("id", account.id().value())
                .param("tenant", account.tenantId().value())
                .param("currency", account.currency().code())
                .param("normalSign", (short) account.type().normalSign())
                .param("nonNegative", account.type().nonNegative())
                .param("updatedAt", createdAt)
                .update();
    }

    @Override
    public Optional<Account> find(TenantId tenant, AccountId account) {
        return jdbc.sql(SELECT_ACCOUNT + "AND id = :id")
                .param("tenant", tenant.value())
                .param("id", account.value())
                .query(JdbcAccountStore::account)
                .optional();
    }

    @Override
    public Optional<Account> findSystem(TenantId tenant, AccountType type, CurrencyCode currency) {
        if (!type.system()) {
            throw new IllegalArgumentException(type + " isn't a system account type");
        }
        return jdbc.sql(SELECT_ACCOUNT + "AND type = :type AND currency = :currency")
                .param("tenant", tenant.value())
                .param("type", type.name())
                .param("currency", currency.code())
                .query(JdbcAccountStore::account)
                .optional();
    }

    @Override
    public List<Account> findAll(TenantId tenant, Collection<AccountId> accounts) {
        if (accounts.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(SELECT_ACCOUNT + "AND id IN (:ids)")
                .param("tenant", tenant.value())
                .param("ids", accounts.stream().map(AccountId::value).toList())
                .query(JdbcAccountStore::account)
                .list();
    }

    @Override
    public Optional<AccountBalance> balance(TenantId tenant, AccountId account) {
        return selectBalance(BalanceRows.SELECT + "AND b.account_id = :id", tenant, account);
    }

    @Override
    public Optional<AccountBalance> lockBalance(TenantId tenant, AccountId account) {
        return selectBalance(BalanceRows.SELECT + "AND b.account_id = :id FOR UPDATE OF b", tenant, account);
    }

    @Override
    public void saveHeld(AccountBalance balance, Instant at) {
        jdbc.sql("UPDATE account_balance SET held = :held, updated_at = :at WHERE account_id = :id")
                .param("held", balance.held())
                .param("at", Timestamp.from(at))
                .param("id", balance.accountId().value())
                .update();
    }

    private Optional<AccountBalance> selectBalance(String sql, TenantId tenant, AccountId account) {
        return jdbc.sql(sql)
                .param("tenant", tenant.value())
                .param("id", account.value())
                .query(BalanceRows::map)
                .optional();
    }

    private static Account account(ResultSet rs, int rowNum) throws SQLException {
        return new Account(
                new AccountId(rs.getObject("id", UUID.class)),
                new TenantId(rs.getObject("tenant_id", UUID.class)),
                AccountType.valueOf(rs.getString("type")),
                CurrencyCode.of(rs.getString("currency")),
                rs.getString("holder_ref"),
                rs.getTimestamp("created_at").toInstant());
    }
}
