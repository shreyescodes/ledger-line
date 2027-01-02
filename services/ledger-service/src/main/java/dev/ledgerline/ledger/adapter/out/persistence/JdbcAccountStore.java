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
import java.util.OptionalInt;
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
        String unlessThere = "(tenant_id, type, currency)"
                + " WHERE type NOT IN ('CUSTOMER_WALLET', 'MERCHANT') AND part_of IS NULL";
        if (!insert(account, null, null, unlessThere)) {
            throw new SystemAccountExistsException(account.type(), account.currency());
        }
    }

    @Override
    @Transactional
    public boolean createPart(Account part, AccountId whole, int number) {
        return insert(part, whole.value(), number, "(part_of, part) WHERE part_of IS NOT NULL");
    }

    /** @param conflict the unique index that says whether the account is there already */
    private boolean insert(Account account, UUID partOf, Integer part, String conflict) {
        Timestamp createdAt = Timestamp.from(account.createdAt());
        int created = jdbc.sql("""
                        INSERT INTO account (id, tenant_id, type, currency, holder_ref, created_at, part_of, part)
                        VALUES (:id, :tenant, :type, :currency, :holderRef, :createdAt, :partOf, :part)
                        ON CONFLICT %s DO NOTHING
                        """.formatted(conflict))
                .param("id", account.id().value())
                .param("tenant", account.tenantId().value())
                .param("type", account.type().name())
                .param("currency", account.currency().code())
                .param("holderRef", account.holderRef())
                .param("createdAt", createdAt)
                .param("partOf", partOf)
                .param("part", part)
                .update();
        if (created == 0) {
            return false;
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
        return true;
    }

    @Override
    public OptionalInt parts(TenantId tenant, AccountId account) {
        return jdbc.sql("SELECT parts FROM account WHERE tenant_id = :tenant AND id = :id")
                .param("tenant", tenant.value())
                .param("id", account.value())
                .query(Integer.class)
                .optional()
                .map(OptionalInt::of)
                .orElseGet(OptionalInt::empty);
    }

    @Override
    public boolean shareAmong(TenantId tenant, AccountId account, int number) {
        return jdbc.sql("UPDATE account SET parts = :parts WHERE tenant_id = :tenant AND id = :id AND part_of IS NULL")
                        .param("parts", number)
                        .param("tenant", tenant.value())
                        .param("id", account.value())
                        .update()
                == 1;
    }

    @Override
    public List<AccountBalance> lockBalances(TenantId tenant, AccountId account) {
        // Not "a.id = :id OR a.part_of = :id": for the many accounts without parts, this is two index lookups.
        return jdbc.sql(BalanceRows.SELECT + """
                        AND b.account_id = ANY (ARRAY(
                              SELECT :id::uuid UNION ALL SELECT p.id FROM account p WHERE p.part_of = :id))
                        ORDER BY b.account_id
                        FOR UPDATE OF b
                        """)
                .param("tenant", tenant.value())
                .param("id", account.value())
                .query(BalanceRows::map)
                .list();
    }

    @Override
    public List<AccountBalance> balances(TenantId tenant, AccountId account) {
        return jdbc.sql(BalanceRows.SELECT + "AND (a.id = :id OR a.part_of = :id) ORDER BY a.part NULLS FIRST")
                .param("tenant", tenant.value())
                .param("id", account.value())
                .query(BalanceRows::map)
                .list();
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
        return jdbc.sql(SELECT_ACCOUNT + "AND type = :type AND currency = :currency AND part_of IS NULL")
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
