package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.instant;
import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.payment.application.AddressStore;
import dev.ledgerline.payment.domain.PaymentAddress;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.payment.domain.Vpa;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAddressStore implements AddressStore {

    private final JdbcClient jdbc;

    JdbcAddressStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(PaymentAddress address) {
        // Of two requests for the same address one waits here until the other has committed.
        return jdbc.sql("""
                        INSERT INTO payment_address (id, tenant_id, address, account_id, created_at)
                        VALUES (:id, :tenant, :address, :account, :createdAt)
                        ON CONFLICT (tenant_id, address) DO NOTHING
                        """)
                        .param("id", address.id())
                        .param("tenant", address.tenant().value())
                        .param("address", address.vpa().value())
                        .param("account", address.account())
                        .param("createdAt", timestamp(address.createdAt()))
                        .update()
                == 1;
    }

    @Override
    public Optional<PaymentAddress> find(TenantId tenant, UUID id) {
        return jdbc.sql("SELECT * FROM payment_address WHERE tenant_id = :tenant AND id = :id")
                .param("tenant", tenant.value())
                .param("id", id)
                .query(JdbcAddressStore::address)
                .optional();
    }

    @Override
    public Optional<PaymentAddress> find(TenantId tenant, Vpa vpa) {
        return jdbc.sql("SELECT * FROM payment_address WHERE tenant_id = :tenant AND address = :address")
                .param("tenant", tenant.value())
                .param("address", vpa.value())
                .query(JdbcAddressStore::address)
                .optional();
    }

    @Override
    public List<PaymentAddress> inUse(TenantId tenant, UUID account) {
        return jdbc.sql("""
                        SELECT * FROM payment_address
                        WHERE tenant_id = :tenant AND account_id = :account AND released_at IS NULL
                        ORDER BY id
                        """)
                .param("tenant", tenant.value())
                .param("account", account)
                .query(JdbcAddressStore::address)
                .list();
    }

    @Override
    public void save(PaymentAddress address) {
        jdbc.sql("UPDATE payment_address SET released_at = :releasedAt WHERE id = :id")
                .param("releasedAt", timestamp(address.releasedAt()))
                .param("id", address.id())
                .update();
    }

    private static PaymentAddress address(ResultSet rs, int rowNum) throws SQLException {
        return new PaymentAddress(
                rs.getObject("id", UUID.class),
                new TenantId(rs.getObject("tenant_id", UUID.class)),
                new Vpa(rs.getString("address")),
                rs.getObject("account_id", UUID.class),
                instant(rs, "created_at"),
                instant(rs, "released_at"));
    }
}
