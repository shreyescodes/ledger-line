package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.PaymentAddress;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.payment.domain.Vpa;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Payment addresses, those that were given up included. */
public interface AddressStore {

    /** Returns false, and saves nothing, if the tenant has or had this address already. */
    boolean insert(PaymentAddress address);

    Optional<PaymentAddress> find(TenantId tenant, UUID id);

    Optional<PaymentAddress> find(TenantId tenant, Vpa vpa);

    /** The addresses in use that lead to this account, oldest first. */
    List<PaymentAddress> inUse(TenantId tenant, UUID account);

    /** Saves whether the address is in use. Nothing else about it can change. */
    void save(PaymentAddress address);
}
